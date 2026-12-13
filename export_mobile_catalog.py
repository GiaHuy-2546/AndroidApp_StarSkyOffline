#!/usr/bin/env python3
"""Export merged star catalog to compact flat-binary format (v2) for mobile.

Binary layout (little-endian):
  Header (24 bytes):
    - magic: 4 bytes ("STAR")
    - version: uint32 (2)
    - count: uint32 (N stars, sorted brightest-first)
    - string_table_bytes: uint32 (UTF-8 name table size at EOF)
    - ref_epoch: float64 (2016.0)
  Records (N * 44 bytes each):
    - source_id: uint64
    - ra_deg: float64
    - dec_deg: float64
    - hip: int32
    - pmra_masyr: float32
    - pmdec_masyr: float32
    - g_mag: float32
    - name_offset: uint16
    - name_len: uint8
    - reserved: uint8
  String table:
    - UTF-8 bytes of star names
"""
from __future__ import annotations

import argparse
import struct
from pathlib import Path
import numpy as np

MAGIC = b'STAR'
VERSION = 2
HEADER_STRUCT = struct.Struct('<4sIIId')
RECORD_DTYPE = np.dtype([
    ('source_id', '<u8'),
    ('ra_deg', '<f8'),
    ('dec_deg', '<f8'),
    ('hip', '<i4'),
    ('pmra_masyr', '<f4'),
    ('pmdec_masyr', '<f4'),
    ('g_mag', '<f4'),
    ('name_offset', '<u2'),
    ('name_len', '<u1'),
    ('reserved', '<u1'),
])


def export_binary(npz_path: Path, out_path: Path, max_mag: float | None = None) -> int:
    data = np.load(npz_path)
    g_mag = data['g_mag'].astype(np.float32)

    mask = np.isfinite(g_mag)
    if max_mag is not None:
        mask &= g_mag <= max_mag

    indices = np.flatnonzero(mask)
    indices = indices[np.argsort(g_mag[indices])]

    ref_epoch = float(data['ref_epoch'][0]) if 'ref_epoch' in data and len(data['ref_epoch']) > 0 else 2016.0
    hips = data['hip'][indices].astype(np.int32) if 'hip' in data else np.zeros(len(indices), dtype=np.int32)
    names = data['name'][indices] if 'name' in data else np.full(len(indices), '', dtype=str)

    records = np.empty(len(indices), dtype=RECORD_DTYPE)
    records['source_id'] = data['source_id'][indices].astype(np.uint64)
    records['ra_deg'] = data['ra_deg'][indices].astype(np.float64)
    records['dec_deg'] = data['dec_deg'][indices].astype(np.float64)
    records['hip'] = hips
    records['pmra_masyr'] = data['pmra_masyr'][indices].astype(np.float32)
    records['pmdec_masyr'] = data['pmdec_masyr'][indices].astype(np.float32)
    records['g_mag'] = g_mag[indices]
    records['reserved'] = 0

    str_buf = bytearray()
    offsets = np.zeros(len(indices), dtype=np.uint16)
    lengths = np.zeros(len(indices), dtype=np.uint8)
    for k, raw_name in enumerate(names):
        text = str(raw_name).strip()
        if text:
            encoded = text.encode('utf-8')[:255]
            if len(str_buf) + len(encoded) <= 65535:
                offsets[k] = len(str_buf)
                lengths[k] = len(encoded)
                str_buf.extend(encoded)

    records['name_offset'] = offsets
    records['name_len'] = lengths

    out_path.parent.mkdir(parents=True, exist_ok=True)
    with out_path.open('wb') as f:
        f.write(HEADER_STRUCT.pack(MAGIC, VERSION, len(records), len(str_buf), ref_epoch))
        f.write(records.tobytes())
        f.write(str_buf)

    return len(records)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--catalog', type=Path, default=Path('data/stars_merged_g8.npz'))
    parser.add_argument('--max-mag', type=float, default=None, help='Optional G-mag cutoff')
    parser.add_argument('--output', type=Path, default=Path('android_starter/app/src/main/assets/stars_g8.bin'))
    args = parser.parse_args()

    if not args.catalog.exists():
        raise FileNotFoundError(f'Catalog not found: {args.catalog}')

    count = export_binary(args.catalog, args.output, args.max_mag)
    size_mib = args.output.stat().st_size / (1024 ** 2)
    print(f'Exported {count:,} stars -> {args.output} ({size_mib:.2f} MiB)')


if __name__ == '__main__':
    main()
