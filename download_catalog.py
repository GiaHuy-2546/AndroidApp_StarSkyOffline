#!/usr/bin/env python3
"""Download a magnitude-limited Gaia DR3 star catalog and save a compact NPZ."""
from __future__ import annotations

import argparse
from pathlib import Path
import numpy as np
from astropy.table import Table, vstack
from astroquery.gaia import Gaia


BATCH_SIZE = 40000


def fetch_gaia_catalog(max_mag: float) -> Table:
    """Fetch all Gaia DR3 rows up to max_mag using source_id keyset pagination."""
    Gaia.ROW_LIMIT = -1
    batches: list[Table] = []
    last_source_id: int | None = None

    while True:
        cursor_filter = f'AND source_id > {last_source_id}' if last_source_id is not None else ''
        query = f"""
        SELECT TOP {BATCH_SIZE} source_id, ra, dec, ref_epoch, pmra, pmdec, phot_g_mean_mag
        FROM gaiadr3.gaia_source
        WHERE phot_g_mean_mag IS NOT NULL
          AND phot_g_mean_mag <= {max_mag}
          AND ra IS NOT NULL AND dec IS NOT NULL
          {cursor_filter}
        ORDER BY source_id ASC
        """
        batch_num = len(batches) + 1
        print(f'Submitting asynchronous Gaia DR3 query (batch {batch_num})...')
        job = Gaia.launch_job_async(query, dump_to_file=False, verbose=False)
        batch = job.get_results()
        print(f'  Batch {batch_num}: {len(batch):,} rows')
        if len(batch) == 0:
            break
        batches.append(batch)
        if len(batch) < BATCH_SIZE:
            break
        last_source_id = int(batch['source_id'][-1])

    if not batches:
        raise RuntimeError('Gaia DR3 query returned 0 rows.')
    return vstack(batches, metadata_conflicts='silent') if len(batches) > 1 else batches[0]


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--max-mag', type=float, default=8.0,
                        help='Gaia G-band magnitude limit; smaller means brighter (default: 8)')
    parser.add_argument('--out-dir', type=Path, default=Path('data'))
    args = parser.parse_args()

    args.out_dir.mkdir(parents=True, exist_ok=True)
    csv_path = args.out_dir / f'gaia_dr3_g_le_{args.max_mag:g}.csv'
    npz_path = args.out_dir / f'gaia_dr3_g_le_{args.max_mag:g}.npz'

    table = fetch_gaia_catalog(args.max_mag)
    print(f'Received {len(table):,} rows total')

    # Preserve the original tabular export for inspection/reproducibility.
    table.write(csv_path, format='csv', overwrite=True)

    def as_float(name: str) -> np.ndarray:
        col = table[name]
        if hasattr(col, 'filled'):
            col = col.filled(np.nan)
        return np.asarray(col, dtype=np.float64)

    # Gaia pmra is mu_alpha*cos(dec), matching Astropy's pm_ra_cosdec.
    # Missing proper motions are set to zero for this first-pass prediction.
    arrays = {
        'source_id': np.asarray(table['source_id'], dtype=np.uint64),
        'ra_deg': as_float('ra').astype(np.float64),
        'dec_deg': as_float('dec').astype(np.float64),
        'ref_epoch': as_float('ref_epoch').astype(np.float64),
        'pmra_masyr': np.nan_to_num(as_float('pmra'), nan=0.0).astype(np.float32),
        'pmdec_masyr': np.nan_to_num(as_float('pmdec'), nan=0.0).astype(np.float32),
        'g_mag': as_float('phot_g_mean_mag').astype(np.float32),
    }
    np.savez_compressed(npz_path, **arrays)

    print(f'CSV: {csv_path} ({csv_path.stat().st_size / 1024**2:.1f} MiB)')
    print(f'NPZ: {npz_path} ({npz_path.stat().st_size / 1024**2:.1f} MiB)')
    print('Done. The NPZ file is the runtime catalog; no network is needed to use it.')


if __name__ == '__main__':
    main()
