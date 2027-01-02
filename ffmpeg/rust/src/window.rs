//! Draws decoded pictures on an Android surface.

use std::ffi::c_void;
use std::slice;

use jni::JNIEnv;
use jni::objects::JObject;

use crate::android_log;
use crate::picture::{Yv12, chroma, copy_plane};

/// Android's YV12 pixel format (`HAL_PIXEL_FORMAT_YV12`).
const FORMAT_YV12: i32 = 0x3231_5659;
/// `ADATASPACE_BT601_625` and `ADATASPACE_BT709`, both limited range.
const DATASPACE_BT601: i32 = 281_149_440;
const DATASPACE_BT709: i32 = 281_083_904;
/// Pictures this high or higher use HD colour unless the file says otherwise, and MPEG-4 in AVI doesn't say.
const HD_HEIGHT: i32 = 720;

#[repr(C)]
struct ANativeWindow {
    _opaque: [u8; 0],
}

/// `ANativeWindow_Buffer` from android/native_window.h.
#[repr(C)]
struct WindowBuffer {
    width: i32,
    height: i32,
    /// In pixels, which for YV12 is bytes of a luma row.
    stride: i32,
    format: i32,
    bits: *mut c_void,
    reserved: [u32; 6],
}

#[link(name = "android")]
unsafe extern "C" {
    fn ANativeWindow_fromSurface(env: *mut jni::sys::JNIEnv, surface: jni::sys::jobject) -> *mut ANativeWindow;
}

// libandroid has most of these too, but not setBuffersDataSpace.
#[link(name = "nativewindow")]
unsafe extern "C" {
    fn ANativeWindow_release(window: *mut ANativeWindow);
    fn ANativeWindow_setBuffersGeometry(window: *mut ANativeWindow, width: i32, height: i32, format: i32) -> i32;
    fn ANativeWindow_setBuffersDataSpace(window: *mut ANativeWindow, data_space: i32) -> i32;
    fn ANativeWindow_lock(window: *mut ANativeWindow, buffer: *mut WindowBuffer, dirty: *mut c_void) -> i32;
    fn ANativeWindow_unlockAndPost(window: *mut ANativeWindow) -> i32;
}

/// One picture in planar 4:2:0, as `VideoDecoder::copy_frame` lays it out.
pub struct Picture<'a> {
    pub planes: &'a [u8],
    pub width: i32,
    pub height: i32,
    pub y_stride: usize,
    pub uv_stride: usize,
}

/// Owns a reference to the window behind a Java surface.
pub struct Window {
    raw: *mut ANativeWindow,
    size: (i32, i32),
}

impl Window {
    pub fn from_surface(env: &JNIEnv, surface: &JObject) -> Option<Self> {
        // SAFETY: env and surface are valid for this JNI call. The result is a new reference, or null.
        let raw = unsafe { ANativeWindow_fromSurface(env.get_raw(), surface.as_raw()) };
        (!raw.is_null()).then_some(Self { raw, size: (0, 0) })
    }

    /// Shows `picture`. Returns false when the surface can't take it, for example because it is going away.
    pub fn draw(&mut self, picture: &Picture<'_>) -> bool {
        let (Ok(width), Ok(height)) = (usize::try_from(picture.width), usize::try_from(picture.height)) else {
            return false;
        };
        let (chroma_width, chroma_height) = (chroma(width), chroma(height));
        let (Some(y_len), Some(uv_len)) =
            (picture.y_stride.checked_mul(height), picture.uv_stride.checked_mul(chroma_height))
        else {
            return false;
        };
        let (Some(y), Some(u), Some(v)) = (
            picture.planes.get(..y_len),
            picture.planes.get(y_len..y_len + uv_len),
            picture.planes.get(y_len + uv_len..y_len + 2 * uv_len),
        ) else {
            return false;
        };
        if self.size != (picture.width, picture.height) {
            // SAFETY: self.raw is a live window owned by self.
            if unsafe { ANativeWindow_setBuffersGeometry(self.raw, picture.width, picture.height, FORMAT_YV12) } != 0 {
                android_log::error("The surface refused the picture's size or format.");
                return false;
            }
            let colors = if picture.height >= HD_HEIGHT { DATASPACE_BT709 } else { DATASPACE_BT601 };
            // SAFETY: as above. A refusal only leaves the default colours.
            unsafe { ANativeWindow_setBuffersDataSpace(self.raw, colors) };
            self.size = (picture.width, picture.height);
        }

        let mut buffer =
            WindowBuffer { width: 0, height: 0, stride: 0, format: 0, bits: std::ptr::null_mut(), reserved: [0; 6] };
        // SAFETY: self.raw is live and buffer is writable. A null dirty region means the whole window.
        if unsafe { ANativeWindow_lock(self.raw, &mut buffer, std::ptr::null_mut()) } != 0 {
            return false;
        }
        let drawn = (|| {
            if buffer.bits.is_null() || buffer.format != FORMAT_YV12 {
                return false;
            }
            let (Ok(stride), Ok(rows)) = (usize::try_from(buffer.stride), usize::try_from(buffer.height)) else {
                return false;
            };
            let Some(layout) = Yv12::new(stride, rows) else { return false };
            let length = layout.u_offset + layout.chroma_stride * chroma(rows);
            // SAFETY: a locked YV12 buffer is exactly this layout, and only this thread has it until it is posted.
            let pixels = unsafe { slice::from_raw_parts_mut(buffer.bits.cast::<u8>(), length) };
            let (luma, colour) = pixels.split_at_mut(layout.v_offset);
            let (to_v, to_u) = colour.split_at_mut(layout.u_offset - layout.v_offset);
            copy_plane(y, picture.y_stride, luma, stride, width, height)
                && copy_plane(v, picture.uv_stride, to_v, layout.chroma_stride, chroma_width, chroma_height)
                && copy_plane(u, picture.uv_stride, to_u, layout.chroma_stride, chroma_width, chroma_height)
        })();
        // SAFETY: the window was locked above, so it must be posted whether or not the copy worked.
        let posted = unsafe { ANativeWindow_unlockAndPost(self.raw) } == 0;
        drawn && posted
    }
}

impl Drop for Window {
    fn drop(&mut self) {
        // SAFETY: self.raw came from ANativeWindow_fromSurface and is released once.
        unsafe { ANativeWindow_release(self.raw) };
    }
}
