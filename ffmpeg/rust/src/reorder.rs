//! Gives decoded frames their times. Pure, so it is unit tested on the host.
//!
//! A decoder takes packets in decoding order and returns frames in display order. AVI stores no display times, only
//! the packets' decoding order, so a frame can't simply keep its own packet's time: B-frames would jump back and
//! forth. Times are handed out smallest first instead, which is right for AVI and for containers with real times.

use std::cmp::Reverse;
use std::collections::BinaryHeap;

#[derive(Default)]
pub struct FrameTimes {
    waiting: BinaryHeap<Reverse<i64>>,
}

impl FrameTimes {
    /// Call for every packet before it is decoded.
    pub fn packet(&mut self, time_us: i64) {
        self.waiting.push(Reverse(time_us));
    }

    /// The time of the frame just returned. `delay` is how many frames the decoder is still holding back.
    pub fn frame(&mut self, delay: usize) -> Option<i64> {
        let time = self.waiting.pop().map(|Reverse(time)| time);
        self.trim(delay);
        time
    }

    /// Call when a packet returned no frame. Skipped and damaged frames never come out, so without this every one of
    /// them would leave a time behind and the picture would run further and further ahead of the sound.
    pub fn no_frame(&mut self, delay: usize) {
        self.trim(delay);
    }

    pub fn clear(&mut self) {
        self.waiting.clear();
    }

    fn trim(&mut self, delay: usize) {
        while self.waiting.len() > delay {
            self.waiting.pop();
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn without_b_frames_every_frame_keeps_its_packets_time() {
        let mut times = FrameTimes::default();
        for time in [0, 40, 80] {
            times.packet(time);
            assert_eq!(times.frame(0), Some(time));
        }
    }

    #[test]
    fn avi_times_in_decoding_order_come_out_in_display_order() {
        let mut times = FrameTimes::default();
        times.packet(0);
        times.no_frame(1);
        let mut shown = Vec::new();
        for time in [40, 80, 120, 160] {
            times.packet(time);
            shown.extend(times.frame(1));
        }
        assert_eq!(shown, [0, 40, 80, 120]);
    }

    #[test]
    fn real_display_times_come_out_sorted() {
        let mut times = FrameTimes::default();
        // I0 P2 B1 P4 B3 as stored by MP4 and MKV.
        times.packet(0);
        times.no_frame(1);
        let mut shown = Vec::new();
        for time in [80, 40, 160, 120] {
            times.packet(time);
            shown.extend(times.frame(1));
        }
        assert_eq!(shown, [0, 40, 80, 120]);
    }

    #[test]
    fn skipped_frames_do_not_make_later_frames_early() {
        let mut times = FrameTimes::default();
        times.packet(0);
        assert_eq!(times.frame(0), Some(0));
        for time in [40, 80] {
            times.packet(time);
            times.no_frame(0);
        }
        times.packet(120);
        assert_eq!(times.frame(0), Some(120));
    }

    #[test]
    fn a_seek_forgets_the_old_times() {
        let mut times = FrameTimes::default();
        times.packet(900);
        times.clear();
        times.packet(40);
        assert_eq!(times.frame(0), Some(40));
    }
}
