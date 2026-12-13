"""Zero-Astropy, pure-NumPy astrometry core for offline star visibility.

Designed to be directly portable to C/C++, Kotlin, or Swift on mobile devices.
Transforms ICRS catalog coordinates (with proper motion at ref_epoch) to
local horizontal coordinates (Azimuth, Altitude) using:
- Tangent-plane proper-motion propagation
- IAU 1976 (Lieske 1979) 3D precession matrix from J2000.0 to mean of date
- First-order nutation in longitude (Equation of the Equinoxes)
- Greenwich Apparent Sidereal Time (GAST) -> Local Apparent Sidereal Time
- 3D vector rotation to ENU (East-North-Up) topocentric frame (no refraction)
"""
from __future__ import annotations

from datetime import datetime, timezone
import numpy as np

DEG2RAD = np.pi / 180.0
RAD2DEG = 180.0 / np.pi
ARCSEC2RAD = np.pi / (180.0 * 3600.0)
MAS2RAD = ARCSEC2RAD * 1e-3

# Terrestrial Time minus UTC (TAI-UTC = 37s since 2017-01-01; TT-TAI = 32.184s).
TT_MINUS_UTC_DAYS = 69.184 / 86400.0
J2000_JD = 2451545.0


def datetime_to_jd_utc(dt: datetime) -> float:
    """Convert an aware datetime to Julian Date (UTC)."""
    utc = dt.astimezone(timezone.utc)
    year = utc.year
    month = utc.month
    day = utc.day + (
        utc.hour
        + (utc.minute + (utc.second + utc.microsecond * 1e-6) / 60.0) / 60.0
    ) / 24.0

    if month <= 2:
        year -= 1
        month += 12

    a = year // 100
    b = 2 - a + (a // 4)
    return int(365.25 * (year + 4716)) + int(30.6001 * (month + 1)) + day + b - 1524.5


def precession_matrix_j2000(t_centuries: float) -> np.ndarray:
    """3x3 IAU 1976 precession matrix from J2000.0 to mean equator/equinox of date."""
    t = t_centuries
    t2 = t * t
    t3 = t2 * t

    zeta = (2306.2181 * t + 0.30188 * t2 + 0.017998 * t3) * ARCSEC2RAD
    z = (2306.2181 * t + 1.09468 * t2 + 0.018203 * t3) * ARCSEC2RAD
    theta = (2004.3109 * t - 0.42665 * t2 - 0.041833 * t3) * ARCSEC2RAD

    cz, sz = np.cos(zeta), np.sin(zeta)
    cz2, sz2 = np.cos(z), np.sin(z)
    ct, st = np.cos(theta), np.sin(theta)

    # P = Rz(-z) * Ry(theta) * Rz(-zeta)
    return np.array([
        [cz2 * ct * cz - sz2 * sz, -cz2 * ct * sz - sz2 * cz, -cz2 * st],
        [sz2 * ct * cz + cz2 * sz, -sz2 * ct * sz + cz2 * cz, -sz2 * st],
        [st * cz, -st * sz, ct],
    ], dtype=np.float64)


def gast_radians(jd_utc: float, t_tt: float) -> float:
    """Greenwich Apparent Sidereal Time in radians."""
    d_ut1 = jd_utc - J2000_JD
    t_ut1 = d_ut1 / 36525.0

    # IAU 1982 / Meeus GMST in degrees
    gmst_deg = (
        280.46061837
        + 360.98564736629 * d_ut1
        + 0.000387933 * t_ut1 * t_ut1
        - (t_ut1 * t_ut1 * t_ut1) / 38710000.0
    ) % 360.0

    # Leading nutation terms for Equation of the Equinoxes (~1" accuracy)
    omega = (125.04452 - 1934.136261 * t_tt) * DEG2RAD
    l_sun = (280.4665 + 36000.7698 * t_tt) * DEG2RAD
    l_moon = (218.3165 + 481267.8813 * t_tt) * DEG2RAD

    d_psi_arcsec = -17.20 * np.sin(omega) - 1.32 * np.sin(2.0 * l_sun) - 0.23 * np.sin(2.0 * l_moon)
    eps0_rad = (23.439291 - 0.0130042 * t_tt) * DEG2RAD
    eq_equinox_deg = (d_psi_arcsec * np.cos(eps0_rad)) / 3600.0

    return ((gmst_deg + eq_equinox_deg) % 360.0) * DEG2RAD


def compute_horizontal_coordinates(
    ra_deg: np.ndarray,
    dec_deg: np.ndarray,
    pmra_masyr: np.ndarray,
    pmdec_masyr: np.ndarray,
    ref_epoch_jyear: float,
    obs_dt: datetime,
    lat_deg: float,
    lon_deg: float,
) -> tuple[np.ndarray, np.ndarray, np.ndarray, np.ndarray]:
    """Compute (ra_at_date_deg, dec_at_date_deg, azimuth_deg, altitude_deg).

    Azimuth is clockwise from true North (N=0, E=90, S=180, W=270).
    Altitude is geometric (no atmospheric refraction).
    """
    jd_utc = datetime_to_jd_utc(obs_dt)
    jd_tt = jd_utc + TT_MINUS_UTC_DAYS
    t_tt = (jd_tt - J2000_JD) / 36525.0

    # 1. Propagate proper motion in ICRS using local tangent-plane vectors
    ra0 = np.asarray(ra_deg, dtype=np.float64) * DEG2RAD
    dec0 = np.asarray(dec_deg, dtype=np.float64) * DEG2RAD

    cos_ra0 = np.cos(ra0)
    sin_ra0 = np.sin(ra0)
    cos_dec0 = np.cos(dec0)
    sin_dec0 = np.sin(dec0)

    # Unit position vector r0 and local East (p0), North (q0) basis vectors
    r0 = np.column_stack((cos_dec0 * cos_ra0, cos_dec0 * sin_ra0, sin_dec0))
    p0 = np.column_stack((-sin_ra0, cos_ra0, np.zeros_like(ra0)))
    q0 = np.column_stack((-sin_dec0 * cos_ra0, -sin_dec0 * sin_ra0, cos_dec0))

    jd_ref = J2000_JD + (ref_epoch_jyear - 2000.0) * 365.25
    dt_years = (jd_tt - jd_ref) / 365.25

    mu_e = np.asarray(pmra_masyr, dtype=np.float64) * (MAS2RAD * dt_years)
    mu_n = np.asarray(pmdec_masyr, dtype=np.float64) * (MAS2RAD * dt_years)

    r_icrs = r0 + p0 * mu_e[:, None] + q0 * mu_n[:, None]
    r_icrs /= np.linalg.norm(r_icrs, axis=1, keepdims=True)

    ra_at_date = np.mod(np.arctan2(r_icrs[:, 1], r_icrs[:, 0]) * RAD2DEG, 360.0)
    dec_at_date = np.arcsin(np.clip(r_icrs[:, 2], -1.0, 1.0)) * RAD2DEG

    # 2. Precess from J2000/ICRS to mean equator/equinox of date
    p_mat = precession_matrix_j2000(t_tt)
    r_date = r_icrs @ p_mat.T

    # 3. Rotate by Local Apparent Sidereal Time to Hour Angle frame
    gast = gast_radians(jd_utc, t_tt)
    lst = gast + lon_deg * DEG2RAD
    cos_lst, sin_lst = np.cos(lst), np.sin(lst)

    # In Hour Angle frame (x toward meridian/south-equator, y toward west, z toward NCP):
    x_eq = r_date[:, 0]
    y_eq = r_date[:, 1]
    z_eq = r_date[:, 2]

    x_ha = cos_lst * x_eq + sin_lst * y_eq
    y_ha = sin_lst * x_eq - cos_lst * y_eq  # West-positive
    z_ha = z_eq

    # 4. Rotate by observer latitude into ENU (East, North, Up)
    lat_rad = lat_deg * DEG2RAD
    sin_lat, cos_lat = np.sin(lat_rad), np.cos(lat_rad)

    east = -y_ha
    north = -sin_lat * x_ha + cos_lat * z_ha
    up = cos_lat * x_ha + sin_lat * z_ha

    altitude_deg = np.arcsin(np.clip(up, -1.0, 1.0)) * RAD2DEG
    azimuth_deg = np.mod(np.arctan2(east, north) * RAD2DEG, 360.0)

    return ra_at_date, dec_at_date, azimuth_deg, altitude_deg
