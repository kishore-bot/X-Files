//! The MPEG-4 (DivX, Xvid) video decoder: packets in, 4:2:0 pictures out.

use std::ffi::c_int;
use std::{ptr, slice};

use crate::android_log;
use crate::decoder::{CodecContext, Frame, Packet, log_av_error};
use crate::error::{self, DECODER_ERROR_INVALID_DATA, DECODER_ERROR_OTHER};
use crate::ffi;
use crate::picture::{chroma, copy_plane, plane_len};
use crate::reorder::FrameTimes;

/// `decode` results besides the decoder error codes. Java's FfmpegVideoDecoder uses the same values.
const NO_FRAME: c_int = 0;
const FRAME_READY: c_int = 1;

/// A decoder instance. Java holds it as a `Box<VideoDecoder>` pointer; `bridge` owns that box and frees it once.
pub struct VideoDecoder {
    codec: CodecContext,
    frame: Frame,
    times: FrameTimes,
    frame_time_us: i64,
}

impl VideoDecoder {
    pub fn open(codec: *const ffi::AVCodec, extradata: Option<&[u8]>) -> Option<Self> {
        let mut context = CodecContext::alloc(codec)?;
        if let Some(extradata) = extradata {
            context.set_extradata(extradata).ok()?;
        }
        // One thread: these pictures are small, and FFmpeg's frame threads would hold back more frames than
        // has_b_frames says, which FrameTimes relies on.
        context.raw_mut().thread_count = 1;
        context.open(codec)?;
        Some(Self { codec: context, frame: Frame::new()?, times: FrameTimes::default(), frame_time_us: 0 })
    }

    pub fn flush(&mut self) {
        // SAFETY: the context is open and live.
        unsafe { ffi::avcodec_flush_buffers(self.codec.as_mut_ptr()) };
        self.times.clear();
    }

    /// Decodes one packet. Returns FRAME_READY, NO_FRAME or a negative decoder error code.
    ///
    /// With `last`, the frame is the final one of the video, which FFmpeg otherwise keeps waiting for more input. The
    /// decoder then needs a key frame next, as after a seek.
    pub fn decode(&mut self, input: *mut u8, input_size: c_int, time_us: i64, last: bool) -> c_int {
        let result = self.decode_packet(input, input_size, time_us);
        if last && self.take_final_frame() { FRAME_READY } else { result }
    }

    /// Ends the stream and keeps the last frame that comes out. Returns false when none was waiting.
    fn take_final_frame(&mut self) -> bool {
        let Some(mut next) = Frame::new() else { return false };
        // SAFETY: the context is open. A null packet tells FFmpeg that no more input follows.
        unsafe { ffi::avcodec_send_packet(self.codec.as_mut_ptr(), ptr::null()) };
        let mut found = false;
        // A separate frame, because a failed receive empties the one it is given.
        // SAFETY: the context is open and the frame is live.
        while unsafe { ffi::avcodec_receive_frame(self.codec.as_mut_ptr(), next.as_mut_ptr()) } == 0 {
            std::mem::swap(&mut self.frame, &mut next);
            self.frame_time_us = self.times.frame(usize::MAX).unwrap_or(self.frame_time_us);
            found = true;
        }
        self.flush();
        found
    }

    fn decode_packet(&mut self, input: *mut u8, input_size: c_int, time_us: i64) -> c_int {
        if input_size == 0 {
            // An empty packet would put FFmpeg in draining mode, after which it takes no more input.
            return NO_FRAME;
        }
        let Some(mut packet) = Packet::new() else {
            android_log::error("Failed to allocate packet.");
            return DECODER_ERROR_OTHER;
        };
        packet.set_payload(input, input_size);
        self.times.packet(time_us);
        // SAFETY: the context is open, and the packet's payload stays valid until this call returns.
        let mut ret = unsafe { ffi::avcodec_send_packet(self.codec.as_mut_ptr(), packet.as_ptr()) };
        let sent = ret == 0;
        if sent {
            // SAFETY: the context is open and the frame is live. FFmpeg drops what the frame held before.
            ret = unsafe { ffi::avcodec_receive_frame(self.codec.as_mut_ptr(), self.frame.as_mut_ptr()) };
        }
        let delay = usize::try_from(self.codec.raw().has_b_frames).unwrap_or(0);
        if ret == 0 {
            self.frame_time_us = self.times.frame(delay).unwrap_or(time_us);
            return FRAME_READY;
        }
        self.times.no_frame(delay);
        if sent && ret == error::AVERROR_EAGAIN {
            return NO_FRAME;
        }
        log_av_error(if sent { "avcodec_receive_frame" } else { "avcodec_send_packet" }, ret);
        error::transform(ret)
    }

    pub fn frame_time_us(&self) -> i64 {
        self.frame_time_us
    }

    pub fn width(&self) -> c_int {
        self.frame.raw().width
    }

    pub fn height(&self) -> c_int {
        self.frame.raw().height
    }

    /// Copies the frame into `target` as Y, U and V planes one after the other. Returns 0 or an error code.
    pub fn copy_frame(&self, target: &mut [u8], y_stride: usize, uv_stride: usize) -> c_int {
        let frame = self.frame.raw();
        if frame.format != ffi::AV_PIX_FMT_YUV420P {
            android_log::error(&format!("Unsupported pixel format {}.", frame.format));
            return DECODER_ERROR_OTHER;
        }
        let (Ok(width), Ok(height)) = (usize::try_from(frame.width), usize::try_from(frame.height)) else {
            return DECODER_ERROR_INVALID_DATA;
        };
        let mut rest = target;
        let planes = [
            (y_stride, width, height),
            (uv_stride, chroma(width), chroma(height)),
            (uv_stride, chroma(width), chroma(height)),
        ];
        for (index, (stride, width, height)) in planes.into_iter().enumerate() {
            let data = frame.data[index];
            let Ok(source_stride) = usize::try_from(frame.linesize[index]) else {
                return DECODER_ERROR_OTHER;
            };
            let (Some(source_len), Some(target_len)) =
                (plane_len(source_stride, width, height), stride.checked_mul(height))
            else {
                return DECODER_ERROR_OTHER;
            };
            if data.is_null() || rest.len() < target_len {
                android_log::error("The picture does not fit its buffer.");
                return DECODER_ERROR_OTHER;
            }
            let (plane, after) = rest.split_at_mut(target_len);
            // SAFETY: a decoded YUV420P frame holds `height` rows of `source_stride` bytes in this plane, and the
            // frame stays referenced by self for the whole copy.
            let source = unsafe { slice::from_raw_parts(data, source_len) };
            if !copy_plane(source, source_stride, plane, stride, width, height) {
                android_log::error("The picture does not fit its buffer.");
                return DECODER_ERROR_OTHER;
            }
            rest = after;
        }
        0
    }
}
