#!/usr/bin/env python3
"""Project catalog stars onto a phone camera image using phone sensor data.

Inputs simulate what an Android/iOS device provides offline:
- GPS: latitude, longitude, height
- Clock: UTC datetime
- Orientation: camera azimuth, altitude (tilt/pitch), roll
- Camera: horizontal FOV (or focal length + sensor width) and image dimensions
"""
from __future__ import annotations

import argparse
import csv
from pathlib import Path
import numpy as np
from PIL import Image, ImageDraw

from predict_visible_stars import parse_datetime
from star_core import DEG2RAD, compute_horizontal_coordinates


def enu_vectors(azimuth_deg: np.ndarray, altitude_deg: np.ndarray) -> np.ndarray:
    """Convert (azimuth, altitude) in degrees to (N, 3) ENU unit vectors."""
    az = np.asarray(azimuth_deg, dtype=np.float64) * DEG2RAD
    alt = np.asarray(altitude_deg, dtype=np.float64) * DEG2RAD
    cos_alt = np.cos(alt)
    return np.column_stack((
        np.sin(az) * cos_alt,  # East
        np.cos(az) * cos_alt,  # North
        np.sin(alt),           # Up
    ))


def camera_basis_from_orientation(
    cam_az_deg: float,
    cam_alt_deg: float,
    cam_roll_deg: float,
) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """Return (right, down, forward) unit vectors in ENU for the phone camera."""
    az = cam_az_deg * DEG2RAD
    alt = cam_alt_deg * DEG2RAD
    roll = cam_roll_deg * DEG2RAD

    forward = np.array([
        np.sin(az) * np.cos(alt),
        np.cos(az) * np.cos(alt),
        np.sin(alt),
    ], dtype=np.float64)

    right0 = np.array([np.cos(az), -np.sin(az), 0.0], dtype=np.float64)
    down0 = np.cross(forward, right0)

    cr, sr = np.cos(roll), np.sin(roll)
    right = right0 * cr + down0 * sr
    down = -right0 * sr + down0 * cr
    return right, down, forward


def project_stars_to_image(
    star_enu: np.ndarray,
    right: np.ndarray,
    down: np.ndarray,
    forward: np.ndarray,
    width: int,
    height: int,
    hfov_deg: float,
) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """Pinhole projection of ENU unit vectors onto image pixels (u, v)."""
    fx = (width * 0.5) / np.tan(0.5 * hfov_deg * DEG2RAD)
    fy = fx
    cx = width * 0.5
    cy = height * 0.5

    x_cam = star_enu @ right
    y_cam = star_enu @ down
    z_cam = star_enu @ forward

    in_front = z_cam > 0.05
    u = np.full(len(star_enu), np.nan, dtype=np.float64)
    v = np.full(len(star_enu), np.nan, dtype=np.float64)
    u[in_front] = cx + fx * (x_cam[in_front] / z_cam[in_front])
    v[in_front] = cy + fy * (y_cam[in_front] / z_cam[in_front])

    in_frame = in_front & (u >= 0.0) & (u < width) & (v >= 0.0) & (v < height)
    return u, v, in_frame


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--catalog', type=Path, default=Path('data/stars_merged_g8.npz'))
    parser.add_argument('--image', type=Path, default=None, help='Optional input photo; creates a night-sky canvas if omitted')
    parser.add_argument('--width', type=int, default=1280, help='Canvas width if --image is omitted')
    parser.add_argument('--height', type=int, default=960, help='Canvas height if --image is omitted')
    parser.add_argument('--lat', type=float, required=True, help='Phone GPS latitude (deg)')
    parser.add_argument('--lon', type=float, required=True, help='Phone GPS longitude (deg, east positive)')
    parser.add_argument('--datetime', required=True, help='ISO-8601 datetime with UTC offset')
    parser.add_argument('--azimuth', type=float, required=True, help='Camera compass azimuth (deg, N=0 E=90)')
    parser.add_argument('--altitude', type=float, required=True, help='Camera tilt above horizon (deg, -90..90)')
    parser.add_argument('--roll', type=float, default=0.0, help='Camera clockwise roll (deg, default: 0)')
    parser.add_argument('--fov', type=float, default=65.0, help='Camera horizontal FOV in degrees (default: 65)')
    parser.add_argument('--max-mag', type=float, default=6.0, help='Max Gaia G magnitude to project (default: 6.0)')
    parser.add_argument('--out-image', type=Path, default=Path('output/sky_overlay.png'))
    parser.add_argument('--out-csv', type=Path, default=Path('output/sky_overlay.csv'))
    args = parser.parse_args()

    obs_dt = parse_datetime(args.datetime)
    data = np.load(args.catalog)
    g_mag = data['g_mag'].astype(np.float64)
    mag_mask = np.isfinite(g_mag) & (g_mag <= args.max_mag)

    ref_epoch = float(data['ref_epoch'][0]) if 'ref_epoch' in data and len(data['ref_epoch']) > 0 else 2016.0
    _, _, star_az, star_alt = compute_horizontal_coordinates(
        ra_deg=data['ra_deg'][mag_mask],
        dec_deg=data['dec_deg'][mag_mask],
        pmra_masyr=data['pmra_masyr'][mag_mask],
        pmdec_masyr=data['pmdec_masyr'][mag_mask],
        ref_epoch_jyear=ref_epoch,
        obs_dt=obs_dt,
        lat_deg=args.lat,
        lon_deg=args.lon,
    )
    sub_ids = data['source_id'][mag_mask]
    sub_mags = g_mag[mag_mask]
    sub_names = data['name'][mag_mask] if 'name' in data else np.full(len(sub_ids), '', dtype=str)

    if args.image is not None:
        img = Image.open(args.image).convert('RGB')
        width, height = img.size
    else:
        width, height = args.width, args.height
        img = Image.new('RGB', (width, height), (8, 12, 24))

    star_vec = enu_vectors(star_az, star_alt)
    right, down, forward = camera_basis_from_orientation(args.azimuth, args.altitude, args.roll)
    u, v, in_frame = project_stars_to_image(star_vec, right, down, forward, width, height, args.fov)

    # Only keep stars above geometric horizon and inside camera frame
    visible_in_frame = np.flatnonzero(in_frame & (star_alt > 0.0))
    visible_in_frame = visible_in_frame[np.argsort(sub_mags[visible_in_frame])]

    draw = ImageDraw.Draw(img)
    # Draw subtle horizon line if visible in frame
    az_samples = np.linspace(0.0, 360.0, 720, endpoint=False)
    h_vec = enu_vectors(az_samples, np.zeros_like(az_samples))
    hu, hv, h_in = project_stars_to_image(h_vec, right, down, forward, width, height, args.fov)
    for k in range(len(az_samples) - 1):
        if h_in[k] and h_in[k + 1] and abs(hu[k] - hu[k + 1]) < width * 0.25:
            draw.line([(hu[k], hv[k]), (hu[k + 1], hv[k + 1])], fill=(45, 90, 65), width=2)

    for idx in visible_in_frame:
        px, py = float(u[idx]), float(v[idx])
        mag = float(sub_mags[idx])
        sname = str(sub_names[idx]).strip()
        radius = max(2.0, 8.0 - mag)
        draw.ellipse((px - radius, py - radius, px + radius, py + radius), outline=(255, 220, 120), width=2)
        if sname or mag <= 3.5:
            label = f'{sname} ({mag:.1f})' if sname else f'G{mag:.1f}'
            draw.text((px + radius + 3, py - 6), label, fill=(200, 230, 255))

    draw.text(
        (16, 16),
        f'Az={args.azimuth:.1f} Alt={args.altitude:.1f} Roll={args.roll:.1f} FOV={args.fov:.0f} | Stars={len(visible_in_frame)}',
        fill=(180, 255, 180),
    )

    args.out_image.parent.mkdir(parents=True, exist_ok=True)
    img.save(args.out_image)

    args.out_csv.parent.mkdir(parents=True, exist_ok=True)
    with args.out_csv.open('w', newline='', encoding='utf-8') as f:
        writer = csv.writer(f)
        writer.writerow(['source_id', 'name', 'pixel_u', 'pixel_v', 'azimuth_deg', 'altitude_deg', 'gaia_g_mag'])
        for idx in visible_in_frame:
            writer.writerow([
                int(sub_ids[idx]),
                str(sub_names[idx]).strip(),
                f'{u[idx]:.2f}',
                f'{v[idx]:.2f}',
                f'{star_az[idx]:.4f}',
                f'{star_alt[idx]:.4f}',
                f'{sub_mags[idx]:.3f}',
            ])

    print(f'Projected {len(visible_in_frame)} stars (G <= {args.max_mag}) into {width}x{height} frame')
    print(f'Image: {args.out_image.resolve()}')
    print(f'CSV:   {args.out_csv.resolve()}')


if __name__ == '__main__':
    main()
