//! Bounded TAR, gzip TAR, single-file gzip and 7z adapters for the archive browser.
use std::collections::{HashMap, HashSet};
use std::fs;
use std::io::{self, Read, SeekFrom};
use std::path::Path;

use document_core::{CancelToken, EngineError, ErrorKind, ReadSeek, Result};
use flate2::read::MultiGzDecoder;
use sevenz_rust2::{ArchiveReader, Password};

use crate::archive_index::{
    ArchiveEntryInfo, ExtractProgress, ExtractSnapshot, MAX_BATCH_BYTES, MAX_BATCH_ENTRIES, MAX_ENTRY_BYTES,
    copy_entry, safe_relative, staging_target,
};

const MAX_SCAN_BYTES: u64 = MAX_BATCH_BYTES + 64 * 1024 * 1024;
const SEVEN_Z_MEMORY_KIB: usize = 64 * 1024;

#[derive(Clone, Copy)]
pub(crate) enum StreamFormat {
    Tar,
    TarGzip,
    /// One gzipped file that is not a TAR, such as notes.txt.gz: a single entry.
    Gzip,
    SevenZip,
}

/// Name for a gzip member when its header carries no usable original file name.
const GZIP_FALLBACK_NAME: &str = "decompressed";

enum Reader {
    Tar(Box<dyn ReadSeek>, StreamFormat),
    Seven(ArchiveReader<Box<dyn ReadSeek>>),
}

pub(crate) struct StreamIndex {
    reader: Reader,
    entries: Vec<ArchiveEntryInfo>,
    cancel: CancelToken,
}

impl StreamIndex {
    pub(crate) fn open(
        mut file: Box<dyn ReadSeek>,
        file_size: u64,
        format: StreamFormat,
        cancel: CancelToken,
    ) -> Result<Self> {
        if file_size > MAX_SCAN_BYTES {
            return Err(EngineError::limit("Archive exceeds the scan limit"));
        }
        let mut entries = Vec::new();
        let mut names = HashSet::new();
        let mut add = |entry: ArchiveEntryInfo| {
            cancel.check()?;
            if entries.len() >= MAX_BATCH_ENTRIES {
                return Err(EngineError::limit("Archive contains too many entries"));
            }
            let relative = safe_relative(&entry.path);
            if let Some(relative) = relative {
                if !names.insert(relative) {
                    return Err(EngineError::malformed("Archive contains duplicate entry paths"));
                }
                entries.push(entry);
            }
            Ok(())
        };
        let reader = match format {
            StreamFormat::SevenZip => {
                let mut reader = ArchiveReader::new_with_memory_limit(file, Password::empty(), SEVEN_Z_MEMORY_KIB)
                    .map_err(seven_error)?;
                reader.set_thread_count(1);
                let mut expanded = 0u64;
                if reader.archive().files.len() > MAX_BATCH_ENTRIES {
                    return Err(EngineError::limit("Archive contains too many entries"));
                }
                for entry in &reader.archive().files {
                    expanded = expanded.saturating_add(entry.size);
                    if expanded > MAX_BATCH_BYTES {
                        return Err(EngineError::limit("7z archive expands beyond the scan limit"));
                    }
                    if let Some(info) = seven_entry(entry) {
                        add(info)?;
                    }
                }
                Reader::Seven(reader)
            }
            StreamFormat::Gzip => {
                let (name, size) = gzip_member(&mut *file, &cancel)?;
                add(entry_info(name, size, file_size, false))?;
                Reader::Tar(file, format)
            }
            StreamFormat::Tar | StreamFormat::TarGzip => {
                walk_tar(&mut file, format, MAX_SCAN_BYTES, &cancel, |entry, _| add(entry))?;
                Reader::Tar(file, format)
            }
        };
        Ok(Self { reader, entries, cancel })
    }

    pub(crate) fn entries(&self) -> &[ArchiveEntryInfo] {
        &self.entries
    }

    pub(crate) fn extract(
        &mut self,
        paths: &[String],
        dest: &Path,
        progress: &ExtractProgress,
    ) -> Result<ExtractSnapshot> {
        if paths.len() > MAX_BATCH_ENTRIES {
            return Err(EngineError::limit("Too many entries selected"));
        }
        let entries: HashMap<_, _> = self.entries.iter().map(|entry| (entry.path.as_str(), entry)).collect();
        let mut wanted = HashSet::new();
        let mut total = 0u64;
        for path in paths {
            let entry = entries
                .get(path.as_str())
                .ok_or_else(|| EngineError::malformed("Entry is missing or has an unsafe path"))?;
            if wanted.insert(path.as_str()) {
                total = total.saturating_add(entry.size);
            }
            if entry.size > MAX_ENTRY_BYTES || total > MAX_BATCH_BYTES {
                return Err(EngineError::limit("Archive selection exceeds the extraction limit"));
            }
        }
        progress.start(total, wanted.len() as u32);
        fs::create_dir_all(dest)?;
        let cancel = &self.cancel;
        let gzip_entry = self.entries.first().cloned();
        let mut extract = |entry: ArchiveEntryInfo, reader: &mut dyn Read| {
            cancel.check()?;
            if !wanted.remove(entry.path.as_str()) {
                return Ok(());
            }
            let path = safe_relative(&entry.path).ok_or_else(|| EngineError::malformed("Unsafe archive path"))?;
            let target = staging_target(dest, &path)?;
            if entry.is_dir {
                fs::create_dir_all(target)?;
            } else {
                let size_before = progress.snapshot().bytes_done;
                copy_entry(reader, &target, progress, cancel)?;
                if progress.snapshot().bytes_done - size_before != entry.size {
                    let _ = fs::remove_file(target);
                    return Err(EngineError::malformed("Archive entry length does not match its header"));
                }
            }
            progress.finish_entry();
            Ok(())
        };
        match &mut self.reader {
            Reader::Tar(file, StreamFormat::Gzip) => {
                if let Some(entry) = gzip_entry {
                    file.seek(SeekFrom::Start(0))?;
                    let mut decoder = MultiGzDecoder::new(&mut **file);
                    let mut member = ScanReader { input: &mut decoder, left: MAX_SCAN_BYTES, cancel };
                    extract(entry, &mut member)?;
                }
            }
            Reader::Tar(file, format) => {
                walk_tar(file, *format, MAX_SCAN_BYTES, cancel, &mut extract)?;
            }
            Reader::Seven(reader) => {
                let mut error = None;
                let result = reader.for_each_entries(|entry, source| {
                    let step: Result<()> = (|| {
                        cancel.check()?;
                        if let Some(entry) = seven_entry(entry) {
                            extract(entry, source)?;
                        }
                        // The reader drains unselected data before the next member in a solid block.
                        // Do that here so cancellation can interrupt the drain.
                        let mut buffer = [0; 16 * 1024];
                        loop {
                            cancel.check()?;
                            if source.read(&mut buffer)? == 0 {
                                break;
                            }
                        }
                        Ok(())
                    })();
                    if let Err(failure) = step {
                        error = Some(failure);
                        return Err(io::Error::other("Archive extraction stopped").into());
                    }
                    Ok(true)
                });
                if let Some(error) = error {
                    return Err(error);
                }
                result.map_err(seven_error)?;
            }
        }
        if !wanted.is_empty() {
            return Err(EngineError::malformed("Some selected entries are missing"));
        }
        Ok(progress.snapshot())
    }
}

fn seven_entry(entry: &sevenz_rust2::ArchiveEntry) -> Option<ArchiveEntryInfo> {
    // Reject anti-items, reparse points and Unix symlinks.
    let attributes = entry.windows_attributes;
    if entry.is_anti_item || attributes & 0x400 != 0 || (attributes >> 16) & 0xf000 == 0xa000 {
        return None;
    }
    Some(entry_info(entry.name.clone(), entry.size, entry.compressed_size, entry.is_directory))
}

fn seven_error(error: sevenz_rust2::Error) -> EngineError {
    match error {
        sevenz_rust2::Error::PasswordRequired => {
            EngineError::new(ErrorKind::UnsupportedEncryption, "Encrypted 7z archives are unsupported")
        }
        sevenz_rust2::Error::MaxMemLimited { .. } => EngineError::limit(error.to_string()),
        _ => EngineError::malformed(error.to_string()),
    }
}

fn walk_tar(
    file: &mut dyn ReadSeek,
    format: StreamFormat,
    limit: u64,
    cancel: &CancelToken,
    mut visit: impl FnMut(ArchiveEntryInfo, &mut dyn Read) -> Result<()>,
) -> Result<()> {
    file.seek(SeekFrom::Start(0))?;
    let mut input: Box<dyn Read + '_> = match format {
        StreamFormat::TarGzip => Box::new(MultiGzDecoder::new(file)),
        _ => Box::new(file),
    };
    let mut archive = tar::Archive::new(ScanReader { input: &mut input, left: limit, cancel });
    let result: Result<()> = (|| {
        let mut name = None;
        let mut pax_size = None;
        for (index, entry) in archive.entries()?.raw(true).enumerate() {
            cancel.check()?;
            if index >= MAX_BATCH_ENTRIES * 3 {
                return Err(EngineError::limit("Archive contains too many records"));
            }
            let mut entry = entry?;
            let kind = entry.header().entry_type();
            if kind.is_gnu_longname()
                || kind.is_gnu_longlink()
                || kind.is_pax_local_extensions()
                || kind.is_pax_global_extensions()
            {
                if entry.size() > 64 * 1024 {
                    return Err(EngineError::limit("TAR extended metadata exceeds 64 KiB"));
                }
                if kind.is_gnu_longname() {
                    let mut path = Vec::new();
                    entry.read_to_end(&mut path)?;
                    while path.last() == Some(&0) {
                        path.pop();
                    }
                    name = Some(utf8_path(&path)?);
                } else if kind.is_pax_local_extensions() || kind.is_pax_global_extensions() {
                    if let Some(extensions) = entry.pax_extensions()? {
                        for field in extensions {
                            let field = field?;
                            match field.key_bytes() {
                                b"path" if kind.is_pax_local_extensions() => {
                                    name = Some(utf8_path(field.value_bytes())?)
                                }
                                b"size" if kind.is_pax_local_extensions() => {
                                    pax_size = Some(
                                        field
                                            .value()
                                            .ok()
                                            .and_then(|value| value.parse::<u64>().ok())
                                            .ok_or_else(|| EngineError::malformed("Invalid PAX size"))?,
                                    );
                                }
                                b"path" | b"size" => {
                                    return Err(EngineError::unsupported("Global PAX path and size are unsupported"));
                                }
                                _ => {}
                            }
                        }
                    }
                }
                continue;
            }
            if pax_size.take().is_some_and(|size| size != entry.size()) {
                return Err(EngineError::unsupported("PAX size overrides are unsupported"));
            }
            let extended_name = name.take();
            if kind.is_file() || kind.is_dir() {
                let path = match extended_name {
                    Some(path) => path,
                    None => utf8_path(&entry.path_bytes())?,
                };
                visit(entry_info(path, entry.size(), 0, kind.is_dir()), &mut entry)?;
            }
        }
        Ok(())
    })();
    cancel.check()?;
    result?;
    // TAR can reach its end marker before gzip has validated its checksum.
    if matches!(format, StreamFormat::TarGzip) {
        let mut remaining = archive.into_inner();
        io::copy(&mut remaining, &mut io::sink()).map_err(|err| cancel.check().err().unwrap_or_else(|| err.into()))?;
    }
    Ok(())
}

fn utf8_path(bytes: &[u8]) -> Result<String> {
    std::str::from_utf8(bytes)
        .map(str::to_owned)
        .map_err(|_| EngineError::unsupported("TAR entries must use UTF-8 names"))
}

fn entry_info(path: String, size: u64, compressed_size: u64, is_dir: bool) -> ArchiveEntryInfo {
    ArchiveEntryInfo {
        path,
        size: if is_dir { 0 } else { size },
        compressed_size,
        is_dir,
        encrypted: false,
        modified_dos: 0,
    }
}

struct ScanReader<'a> {
    input: &'a mut dyn Read,
    left: u64,
    cancel: &'a CancelToken,
}

impl Read for ScanReader<'_> {
    fn read(&mut self, bytes: &mut [u8]) -> io::Result<usize> {
        self.cancel.check().map_err(io::Error::other)?;
        if bytes.is_empty() {
            return Ok(0);
        }
        if self.left == 0 {
            return Err(io::Error::other("Archive exceeds the decompression scan limit"));
        }
        let capacity = bytes.len().min(self.left as usize);
        let count = self.input.read(&mut bytes[..capacity])?;
        self.left -= count as u64;
        Ok(count)
    }
}

/// Recognizes POSIX and pre-ustar archives by their header checksum.
pub(crate) fn is_tar_header(header: &[u8; 512]) -> bool {
    if header.iter().all(|&byte| byte == 0) {
        return true;
    }
    let Ok(value) = std::str::from_utf8(&header[148..156]) else { return false };
    let Ok(expected) = u32::from_str_radix(value.trim_matches([' ', '\0']), 8) else { return false };
    let actual = header[..148].iter().chain(&header[156..]).map(|&byte| u32::from(byte)).sum::<u32>() + 8 * 32;
    expected == actual
}

/// Whether a gzip stream holds a TAR (a .tar.gz) rather than one compressed file (a .gz).
/// Requires a real header: an all-zero first block is treated as gzipped data, not an empty TAR.
pub(crate) fn gzip_holds_tar(file: &mut dyn ReadSeek) -> Result<bool> {
    file.seek(SeekFrom::Start(0))?;
    let mut header = [0u8; 512];
    let mut filled = 0;
    {
        let mut decoder = MultiGzDecoder::new(&mut *file);
        while filled < header.len() {
            let count = decoder.read(&mut header[filled..])?;
            if count == 0 {
                break;
            }
            filled += count;
        }
    }
    file.seek(SeekFrom::Start(0))?;
    Ok(filled == header.len() && header.iter().any(|&byte| byte != 0) && is_tar_header(&header))
}

/// Decompresses a single-file gzip once to learn its size, and names it from the gzip header's original
/// file name. The whole stream is read, so the trailer CRC is checked before the entry is listed.
fn gzip_member(file: &mut dyn ReadSeek, cancel: &CancelToken) -> Result<(String, u64)> {
    file.seek(SeekFrom::Start(0))?;
    let mut decoder = MultiGzDecoder::new(&mut *file);
    let size = {
        let mut member = ScanReader { input: &mut decoder, left: MAX_SCAN_BYTES, cancel };
        io::copy(&mut member, &mut io::sink()).map_err(|err| cancel.check().err().unwrap_or_else(|| err.into()))?
    };
    let name = decoder
        .header()
        .and_then(|header| header.filename())
        .and_then(|bytes| std::str::from_utf8(bytes).ok())
        .and_then(|name| name.rsplit(['/', '\\']).next())
        .map(str::trim)
        .filter(|name| !name.is_empty() && *name != "." && *name != "..")
        .unwrap_or(GZIP_FALLBACK_NAME)
        .to_owned();
    Ok((name, size))
}

#[cfg(test)]
mod tests {
    use std::io::{Cursor, Write};

    use flate2::{Compression, GzBuilder, write::GzEncoder};

    use super::*;
    use crate::archive_index::ArchiveIndex;

    fn gzip(name: Option<&str>, data: &[u8]) -> Vec<u8> {
        let builder = match name {
            Some(name) => GzBuilder::new().filename(name),
            None => GzBuilder::new(),
        };
        let mut encoder = builder.write(Vec::new(), Compression::default());
        encoder.write_all(data).unwrap();
        encoder.finish().unwrap()
    }

    fn open(bytes: Vec<u8>) -> ArchiveIndex {
        let len = bytes.len() as u64;
        ArchiveIndex::open(Box::new(Cursor::new(bytes)), len, CancelToken::default()).unwrap()
    }

    fn extract(index: &mut ArchiveIndex, name: &str, tag: &str) -> Vec<u8> {
        let dir = tempfile::tempdir().unwrap();
        let progress = ExtractProgress::default();
        index.extract_to_dir(&[name.to_string()], dir.path(), &progress, None).unwrap();
        fs::read(dir.path().join(name)).unwrap_or_else(|err| panic!("{tag}: {err}"))
    }

    #[test]
    fn opens_a_single_gzipped_file_under_its_original_name() {
        let text = b"line one\nline two\n".repeat(200);
        let mut index = open(gzip(Some("notes.txt"), &text));
        let entries = index.entries();
        assert_eq!(entries.len(), 1);
        assert_eq!(entries[0].path, "notes.txt");
        assert_eq!(entries[0].size, text.len() as u64);
        assert!(!entries[0].is_dir);
        assert_eq!(extract(&mut index, "notes.txt", "named"), text);
    }

    #[test]
    fn names_a_gzip_without_a_usable_header_name() {
        for name in [None, Some("../"), Some("dir/../")] {
            let mut index = open(gzip(name, b"payload"));
            assert_eq!(index.entries()[0].path, GZIP_FALLBACK_NAME, "{name:?}");
            assert_eq!(extract(&mut index, GZIP_FALLBACK_NAME, "fallback"), b"payload");
        }
        // A path in the header keeps only its last component.
        assert_eq!(open(gzip(Some("logs/app.log"), b"x")).entries()[0].path, "app.log");
    }

    #[test]
    fn opens_small_and_zero_filled_gzip_files_as_single_entries() {
        assert_eq!(open(gzip(Some("tiny.txt"), b"hi")).entries()[0].size, 2);
        let zeros = vec![0u8; 4096];
        let mut index = open(gzip(Some("disk.img"), &zeros));
        assert_eq!(index.entries()[0].path, "disk.img");
        assert_eq!(extract(&mut index, "disk.img", "zeros"), zeros);
    }

    #[test]
    fn still_opens_a_tar_gz_as_an_archive() {
        let mut tar = tar::Builder::new(Vec::new());
        let data = b"inside the tarball";
        let mut header = tar::Header::new_gnu();
        header.set_size(data.len() as u64);
        header.set_mode(0o644);
        header.set_cksum();
        tar.append_data(&mut header, "folder/inner.txt", &data[..]).unwrap();
        let mut encoder = GzEncoder::new(Vec::new(), Compression::default());
        encoder.write_all(&tar.into_inner().unwrap()).unwrap();
        let mut index = open(encoder.finish().unwrap());
        let paths: Vec<_> = index.entries().iter().map(|entry| entry.path.clone()).collect();
        assert_eq!(paths, ["folder/inner.txt"]);
        assert_eq!(extract(&mut index, "folder/inner.txt", "tar.gz"), data);
    }

    #[test]
    fn rejects_a_corrupt_gzip_trailer() {
        let mut bytes = gzip(Some("notes.txt"), b"payload that will fail its checksum");
        let crc = bytes.len() - 8;
        bytes[crc] ^= 0xff;
        let len = bytes.len() as u64;
        assert!(ArchiveIndex::open(Box::new(Cursor::new(bytes)), len, CancelToken::default()).is_err());
    }
}
