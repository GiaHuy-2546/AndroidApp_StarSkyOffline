#!/usr/bin/env python3
"""Predict catalog stars above the local horizon for a location and time."""
from __future__ import annotations

import argparse
from datetime import datetime, timezone
from pathlib import Path
import csv
import time
import numpy as np

from star_core import compute_horizontal_coordinates


def parse_datetime(value: str) -> datetime:
    """Parse ISO-8601 datetime with an explicit UTC offset, e.g. +07:00."""
    dt = datetime.fromisoformat(value)
    if dt.tzinfo is None:
        raise argparse.ArgumentTypeError(
            'Datetime must include a UTC offset, e.g. 2026-12-13T21:00:00+07:00'
        )
    return dt.astimezone(timezone.utc)


def run_astropy_engine(
    data: np.lib.npyio.NpzFile,
    obs_dt: datetime,
    lat_deg: float,
    lon_deg: float,
    height_m: float,
) -> tuple[np.ndarray, np.ndarray, np.ndarray, np.ndarray]:
    """Reference Astropy calculation (slower, requires astropy)."""
    import astropy.units as u
    from astropy.time import Time
    from astropy.coordinates import SkyCoord, EarthLocation, AltAz
    from astropy.utils import iers

    iers.conf.auto_download = False
    iers.conf.auto_max_age = None

    obs_time = Time(obs_dt)
    location = EarthLocation(lat=lat_deg * u.deg, lon=lon_deg * u.deg, height=height_m * u.m)

    if 'ref_epoch' in data and len(data['ref_epoch']) > 0 and np.all(data['ref_epoch'] == data['ref_epoch'][0]):
        ref_obstime = Time(float(data['ref_epoch'][0]), format='jyear')
    else:
        ref_obstime = Time('J2016.0')

    stars = SkyCoord(
        ra=data['ra_deg'] * u.deg,
        dec=data['dec_deg'] * u.deg,
        pm_ra_cosdec=data['pmra_masyr'] * u.mas / u.yr,
        pm_dec=data['pmdec_masyr'] * u.mas / u.yr,
        distance=np.ones(len(data['ra_deg'])) * u.kpc,
        radial_velocity=0 * u.km / u.s,
        obstime=ref_obstime,
        frame='icrs',
    )
    stars_at_date = stars.apply_space_motion(new_obstime=obs_time)
    horizontal = stars_at_date.transform_to(
        AltAz(obstime=obs_time, location=location, pressure=0 * u.hPa)
    )
    return (
        stars_at_date.ra.deg,
        stars_at_date.dec.deg,
        horizontal.az.to_value(u.deg),
        horizontal.alt.to_value(u.deg),
    )


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--catalog', type=Path, default=Path('data/gaia_dr3_g_le_8.npz'))
    parser.add_argument('--lat', type=float, required=True, help='Observer latitude in degrees')
    parser.add_argument('--lon', type=float, required=True, help='Observer longitude in degrees; east positive')
    parser.add_argument('--height', type=float, default=0.0, help='Observer height above sea level in metres')
    parser.add_argument('--datetime', required=True, help='ISO-8601 local datetime with UTC offset')
    parser.add_argument('--min-altitude', type=float, default=0.0,
                        help='Keep stars above this altitude in degrees (default: 0 = geometric horizon)')
    parser.add_argument('--max-mag', type=float, default=None,
                        help='Optional additional Gaia G magnitude cutoff')
    parser.add_argument('--sort', choices=['altitude', 'magnitude'], default='altitude',
                        help='Sort output rows by highest altitude or brightest magnitude (default: altitude)')
    parser.add_argument('--engine', choices=['fast', 'astropy'], default='fast',
                        help='Coordinate engine: fast (pure NumPy, mobile-portable) or astropy (reference)')
    parser.add_argument('--output', type=Path, default=Path('visible_stars.csv'))
    args = parser.parse_args()

    if not args.catalog.exists():
        raise FileNotFoundError(
            f'Catalog not found: {args.catalog}. Run download_catalog.py first.'
        )

    obs_dt = parse_datetime(args.datetime)
    t0 = time.perf_counter()
    data = np.load(args.catalog)

    if args.engine == 'fast':
        ref_epoch = float(data['ref_epoch'][0]) if 'ref_epoch' in data and len(data['ref_epoch']) > 0 else 2016.0
        ra_at_date, dec_at_date, azimuth, altitude = compute_horizontal_coordinates(
            ra_deg=data['ra_deg'],
            dec_deg=data['dec_deg'],
            pmra_masyr=data['pmra_masyr'],
            pmdec_masyr=data['pmdec_masyr'],
            ref_epoch_jyear=ref_epoch,
            obs_dt=obs_dt,
            lat_deg=args.lat,
            lon_deg=args.lon,
        )
    else:
        ra_at_date, dec_at_date, azimuth, altitude = run_astropy_engine(
            data=data,
            obs_dt=obs_dt,
            lat_deg=args.lat,
            lon_deg=args.lon,
            height_m=args.height,
        )

    elapsed_ms = (time.perf_counter() - t0) * 1000.0
    magnitude = data['g_mag'].astype(np.float64)

    mask = np.isfinite(altitude) & (altitude > args.min_altitude)
    if args.max_mag is not None:
        mask &= magnitude <= args.max_mag

    indices = np.flatnonzero(mask)
    if args.sort == 'magnitude':
        indices = indices[np.argsort(magnitude[indices])]
    else:
        indices = indices[np.argsort(altitude[indices])[::-1]]

    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open('w', newline='', encoding='utf-8') as f:
        writer = csv.writer(f)
        writer.writerow([
            'source_id', 'ra_deg_at_date', 'dec_deg_at_date',
            'azimuth_deg', 'altitude_deg', 'gaia_g_mag'
        ])
        for i in indices:
            writer.writerow([
                int(data['source_id'][i]),
                f'{ra_at_date[i]:.8f}',
                f'{dec_at_date[i]:.8f}',
                f'{azimuth[i]:.6f}',
                f'{altitude[i]:.6f}',
                f'{magnitude[i]:.3f}',
            ])

    print(f'Engine: {args.engine} ({elapsed_ms:.1f} ms)')
    print(f'Observation time (UTC): {obs_dt.strftime("%Y-%m-%dT%H:%M:%S.%f")[:-3]}')
    print(f'Catalog rows: {len(data["ra_deg"]):,}')
    print(f'Stars above altitude {args.min_altitude:.2f} deg: {len(indices):,}')
    print(f'Output: {args.output.resolve()}')

    highest_indices = indices[np.argsort(altitude[indices])[::-1]]
    print('\nHighest altitude sample:')
    for i in highest_indices[:10]:
        print(
            f"source_id={int(data['source_id'][i])}  "
            f"Az={azimuth[i]:7.2f} deg  Alt={altitude[i]:6.2f} deg  "
            f"G={magnitude[i]:5.2f}"
        )

    brightest_indices = indices[np.argsort(magnitude[indices])]
    print('\nBrightest sample (lowest Gaia G mag):')
    for i in brightest_indices[:10]:
        print(
            f"source_id={int(data['source_id'][i])}  "
            f"Az={azimuth[i]:7.2f} deg  Alt={altitude[i]:6.2f} deg  "
            f"G={magnitude[i]:5.2f}"
        )


if __name__ == '__main__':
    main()
