//! Sizes and copies for 4:2:0 pictures. Pure, so it is unit tested on the host.

/// Width or height of a chroma plane: half the picture's, rounded up.
pub const fn chroma(size: usize) -> usize {
    size.div_ceil(2)
}

/// Bytes from the first to the last byte a plane uses. The last row needs no padding after it.
pub fn plane_len(stride: usize, width: usize, height: usize) -> Option<usize> {
    if height == 0 {
        return Some(0);
    }
    stride.checked_mul(height - 1)?.checked_add(width)
}

/// Where the planes of an Android YV12 buffer start and how they are laid out: Y, then V, then U.
#[derive(Debug, PartialEq, Eq)]
pub struct Yv12 {
    pub chroma_stride: usize,
    pub v_offset: usize,
    pub u_offset: usize,
}

impl Yv12 {
    /// Android fixes this layout: chroma rows are half the luma stride, rounded up to 16 bytes.
    pub fn new(stride: usize, height: usize) -> Option<Self> {
        let chroma_stride = chroma(stride).checked_next_multiple_of(16)?;
        let v_offset = stride.checked_mul(height)?;
        let u_offset = v_offset.checked_add(chroma_stride.checked_mul(chroma(height))?)?;
        Some(Self { chroma_stride, v_offset, u_offset })
    }
}

/// Copies `height` rows of `width` bytes. Returns false, copying nothing, when a plane is too small for that.
pub fn copy_plane(
    source: &[u8],
    source_stride: usize,
    target: &mut [u8],
    target_stride: usize,
    width: usize,
    height: usize,
) -> bool {
    if width == 0 || height == 0 {
        return true;
    }
    let fits = |length: usize, stride: usize| {
        stride >= width && plane_len(stride, width, height).is_some_and(|needed| length >= needed)
    };
    if !fits(source.len(), source_stride) || !fits(target.len(), target_stride) {
        return false;
    }
    for (from, to) in source.chunks(source_stride).zip(target.chunks_mut(target_stride)).take(height) {
        to[..width].copy_from_slice(&from[..width]);
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rows_are_copied_across_different_strides() {
        let source = [1, 2, 9, 3, 4];
        let mut target = [0; 6];
        assert!(copy_plane(&source, 3, &mut target, 4, 2, 2));
        assert_eq!(target, [1, 2, 0, 0, 3, 4]);
    }

    #[test]
    fn planes_that_are_too_small_are_refused() {
        let mut target = [0; 3];
        assert!(!copy_plane(&[1, 2, 3, 4], 2, &mut target, 2, 2, 2));
        assert!(!copy_plane(&[1, 2, 3, 4], 1, &mut [0; 8], 4, 2, 2));
        assert_eq!(target, [0; 3]);
    }

    #[test]
    fn yv12_planes_follow_androids_layout() {
        assert_eq!(Yv12::new(720, 480), Some(Yv12 { chroma_stride: 368, v_offset: 345_600, u_offset: 433_920 }));
        assert_eq!(Yv12::new(usize::MAX, 2), None);
    }

    #[test]
    fn odd_sizes_round_chroma_up() {
        assert_eq!(chroma(5), 3);
        assert_eq!(plane_len(8, 5, 3), Some(21));
        assert_eq!(plane_len(8, 5, 0), Some(0));
    }
}
