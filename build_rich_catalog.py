#!/usr/bin/env python3
"""Merge Gaia DR3, Hipparcos-2 bright stars, IAU star names, and Stellarium constellations."""
from __future__ import annotations

import argparse
import csv
import io
import json
from pathlib import Path
import numpy as np
import requests
from astropy.table import Table, vstack
from astroquery.gaia import Gaia

from star_core import DEG2RAD, MAS2RAD, RAD2DEG

IAU_NAMES_URL = 'https://raw.githubusercontent.com/cyschneck/iau-star-names/main/iau_proper_stars.csv'
STELLARIUM_WESTERN_URL = 'https://raw.githubusercontent.com/Stellarium/stellarium-skycultures/master/western/index.json'
BATCH_SIZE = 40000


def fetch_paginated_gaia(base_query: str, order_col: str) -> Table:
    """Run paginated async Gaia TAP query using keyset pagination on order_col."""
    Gaia.ROW_LIMIT = -1
    batches: list[Table] = []
    last_val: int | None = None

    while True:
        cursor = f'AND {order_col} > {last_val}' if last_val is not None else ''
        query = f'SELECT TOP {BATCH_SIZE} {base_query} {cursor} ORDER BY {order_col} ASC'
        job = Gaia.launch_job_async(query, dump_to_file=False, verbose=False)
        batch = job.get_results()
        print(f'  batch {len(batches) + 1}: {len(batch):,} rows')
        if len(batch) == 0:
            break
        batches.append(batch)
        if len(batch) < BATCH_SIZE:
            break
        last_val = int(batch[order_col][-1])

    if not batches:
        return Table()
    return vstack(batches, metadata_conflicts='silent') if len(batches) > 1 else batches[0]


def propagate_j1991_to_j2016(
    ra_deg: np.ndarray,
    dec_deg: np.ndarray,
    pmra_masyr: np.ndarray,
    pmdec_masyr: np.ndarray,
) -> tuple[np.ndarray, np.ndarray]:
    """Propagate Hipparcos J1991.25 positions to J2016.0 (+24.75 yr)."""
    dt_years = 2016.0 - 1991.25
    ra0 = ra_deg * DEG2RAD
    dec0 = dec_deg * DEG2RAD
    cos_ra0, sin_ra0 = np.cos(ra0), np.sin(ra0)
    cos_dec0, sin_dec0 = np.cos(dec0), np.sin(dec0)

    r0 = np.column_stack((cos_dec0 * cos_ra0, cos_dec0 * sin_ra0, sin_dec0))
    p0 = np.column_stack((-sin_ra0, cos_ra0, np.zeros_like(ra0)))
    q0 = np.column_stack((-sin_dec0 * cos_ra0, -sin_dec0 * sin_ra0, cos_dec0))

    mu_e = pmra_masyr * (MAS2RAD * dt_years)
    mu_n = pmdec_masyr * (MAS2RAD * dt_years)
    r = r0 + p0 * mu_e[:, None] + q0 * mu_n[:, None]
    r /= np.linalg.norm(r, axis=1, keepdims=True)

    ra_out = np.mod(np.arctan2(r[:, 1], r[:, 0]) * RAD2DEG, 360.0)
    dec_out = np.arcsin(np.clip(r[:, 2], -1.0, 1.0)) * RAD2DEG
    return ra_out, dec_out


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--gaia-npz', type=Path, default=Path('data/gaia_dr3_g_le_8.npz'))
    parser.add_argument('--max-mag', type=float, default=8.0)
    parser.add_argument('--out-npz', type=Path, default=Path('data/stars_merged_g8.npz'))
    parser.add_argument('--out-constellations', type=Path, default=Path('data/constellations.json'))
    parser.add_argument('--android-constellations', type=Path,
                        default=Path('android_starter/app/src/main/assets/constellations.json'))
    args = parser.parse_args()

    gaia = np.load(args.gaia_npz)
    gaia_ids = gaia['source_id'].astype(np.uint64)
    print(f'Loaded Gaia DR3 base: {len(gaia_ids):,} stars')

    print('Fetching Gaia DR3 <-> Hipparcos-2 cross-match...')
    xmatch = fetch_paginated_gaia(
        'source_id, original_ext_source_id FROM gaiadr3.hipparcos2_best_neighbour WHERE 1=1',
        'source_id',
    )
    sid_to_hip: dict[int, int] = {}
    matched_hips: set[int] = set()
    for row in xmatch:
        sid = int(row['source_id'])
        hip = int(row['original_ext_source_id'])
        sid_to_hip[sid] = hip
        matched_hips.add(hip)
    print(f'Cross-matched {len(sid_to_hip):,} Hipparcos stars in Gaia DR3')

    print(f'Fetching Hipparcos-2 stars (hp_mag <= {args.max_mag})...')
    hip_tbl = fetch_paginated_gaia(
        f'hip, ra, dec, pm_ra, pm_de, hp_mag FROM public.hipparcos_newreduction '
        f'WHERE hp_mag IS NOT NULL AND hp_mag <= {args.max_mag} AND ra IS NOT NULL AND dec IS NOT NULL',
        'hip',
    )

    # Keep only Hipparcos stars missing from our Gaia DR3 subset
    gaia_id_set = set(int(x) for x in gaia_ids)
    # Build reverse map of hips present in our gaia_id_set
    present_hips = {sid_to_hip[sid] for sid in gaia_id_set if sid in sid_to_hip}

    missing_mask = np.array([int(h) not in present_hips for h in hip_tbl['hip']], dtype=bool)
    missing_hip = hip_tbl[missing_mask]
    print(f'Hipparcos stars missing from Gaia subset (e.g. saturated bright stars): {len(missing_hip):,}')

    def col_float(tbl: Table, name: str) -> np.ndarray:
        c = tbl[name]
        if hasattr(c, 'filled'):
            c = c.filled(np.nan)
        return np.asarray(c, dtype=np.float64)

    hip_ra_91 = col_float(missing_hip, 'ra')
    hip_dec_91 = col_float(missing_hip, 'dec')
    hip_pmra = np.nan_to_num(col_float(missing_hip, 'pm_ra'), nan=0.0)
    hip_pmdec = np.nan_to_num(col_float(missing_hip, 'pm_de'), nan=0.0)
    hip_mag = col_float(missing_hip, 'hp_mag')
    hip_ids_missing = np.asarray(missing_hip['hip'], dtype=np.int32)

    hip_ra_16, hip_dec_16 = propagate_j1991_to_j2016(hip_ra_91, hip_dec_91, hip_pmra, hip_pmdec)

    # Fetch IAU proper names
    print('Fetching IAU star names...')
    iau_resp = requests.get(IAU_NAMES_URL, timeout=15)
    iau_resp.raise_for_status()
    hip_to_info: dict[int, tuple[str, str, str]] = {}
    reader = csv.DictReader(io.StringIO(iau_resp.text))
    for row in reader:
        hip_str = (row.get('HIP') or '').strip()
        if not hip_str.isdigit():
            continue
        hip_num = int(hip_str)
        if hip_num not in hip_to_info:
            hip_to_info[hip_num] = (
                (row.get('Proper Names') or '').strip(),
                (row.get('Bayer ID') or '').strip(),
                (row.get('Constellation') or '').strip(),
            )
    print(f'Loaded {len(hip_to_info):,} named IAU stars with HIP IDs')

    # Fetch Stellarium western constellations
    print('Fetching Stellarium 88 constellations...')
    stel_resp = requests.get(STELLARIUM_WESTERN_URL, timeout=15)
    stel_resp.raise_for_status()
    stel_data = stel_resp.json()
    constellations = []
    for c in stel_data['constellations']:
        cname = c.get('common_name', {})
        cleaned_lines = [
            [int(v) for v in line if isinstance(v, int)]
            for line in c.get('lines', [])
        ]
        cleaned_lines = [line for line in cleaned_lines if len(line) >= 2]
        constellations.append({
            'iau': c.get('iau', ''),
            'name_en': cname.get('english', ''),
            'name_latin': cname.get('native', ''),
            'lines': cleaned_lines,
        })
    args.out_constellations.parent.mkdir(parents=True, exist_ok=True)
    args.out_constellations.write_text(json.dumps(constellations, ensure_ascii=False, indent=2), encoding='utf-8')
    args.android_constellations.parent.mkdir(parents=True, exist_ok=True)
    args.android_constellations.write_text(json.dumps(constellations, ensure_ascii=False), encoding='utf-8')
    print(f'Saved {len(constellations)} constellations -> {args.out_constellations}')

    # Merge Gaia + missing Hipparcos
    gaia_hips = np.array([sid_to_hip.get(int(sid), 0) for sid in gaia_ids], dtype=np.int32)
    all_source_ids = np.concatenate([gaia_ids, hip_ids_missing.astype(np.uint64)])
    all_hips = np.concatenate([gaia_hips, hip_ids_missing])
    all_ra = np.concatenate([gaia['ra_deg'].astype(np.float64), hip_ra_16])
    all_dec = np.concatenate([gaia['dec_deg'].astype(np.float64), hip_dec_16])
    all_pmra = np.concatenate([gaia['pmra_masyr'].astype(np.float32), hip_pmra.astype(np.float32)])
    all_pmdec = np.concatenate([gaia['pmdec_masyr'].astype(np.float32), hip_pmdec.astype(np.float32)])
    all_mag = np.concatenate([gaia['g_mag'].astype(np.float32), hip_mag.astype(np.float32)])
    all_ref = np.full(len(all_source_ids), 2016.0, dtype=np.float64)

    names = np.array([hip_to_info.get(int(h), ('', '', ''))[0] for h in all_hips], dtype=object)
    bayers = np.array([hip_to_info.get(int(h), ('', '', ''))[1] for h in all_hips], dtype=object)
    consts = np.array([hip_to_info.get(int(h), ('', '', ''))[2] for h in all_hips], dtype=object)

    # Sort brightest first
    order = np.argsort(all_mag)
    args.out_npz.parent.mkdir(parents=True, exist_ok=True)
    np.savez_compressed(
        args.out_npz,
        source_id=all_source_ids[order],
        hip=all_hips[order],
        ra_deg=all_ra[order],
        dec_deg=all_dec[order],
        ref_epoch=all_ref[order],
        pmra_masyr=all_pmra[order],
        pmdec_masyr=all_pmdec[order],
        g_mag=all_mag[order],
        name=names[order].astype(str),
        bayer=bayers[order].astype(str),
        constellation=consts[order].astype(str),
    )

    named_count = int(np.sum(names != ''))
    print(f'Saved merged catalog: {len(all_source_ids):,} stars ({named_count} named) -> {args.out_npz}')


if __name__ == '__main__':
    main()
