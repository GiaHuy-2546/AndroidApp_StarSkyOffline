# StarSky Offline (Android APK + Python Core)

Ứng dụng hỗ trợ **nhận diện sao, hành tinh, thiên hà, hố đen và chòm sao hoàn toàn offline** (dữ liệu Gaia DR3 + Hipparcos-2 + tên sao IAU + 88 chòm sao Stellarium + lịch thiên văn Hệ Mặt Trời).

## 📲 Tải và cài đặt nhanh trên Android (APK)

- **Tải trực tiếp file APK mới nhất (1 chạm, không cần giải nén):**  
  👉 [**Tải StarSkyOffline.apk**](https://github.com/GiaHuy-2546/AndroidApp_StarSkyOffline/releases/download/latest/StarSkyOffline.apk)
- **Trang Release (xem lịch sử build):**  
  👉 https://github.com/GiaHuy-2546/AndroidApp_StarSkyOffline/releases/tag/latest

**Hướng dẫn cài đặt trên điện thoại Android (Android 8.0+):**
1. Bấm vào link tải `StarSkyOffline.apk` ở trên bằng trình duyệt điện thoại.
2. Mở file `.apk` vừa tải về và chọn **Cài đặt** (nếu máy hỏi, bật *Cho phép cài ứng dụng từ nguồn này*).
3. Mở app **StarSky Offline** và cấp quyền **Camera** + **Vị trí (GPS)** để app tự xác định bầu trời tại chỗ bạn đứng.

**Tính năng chính trên app:**
- **Hiển thị**: Tích chọn riêng từng lớp hiển thị trên màn hình (*Sao sáng, Sao mờ, Mặt Trời, Mặt Trăng, Hành tinh, Thiên hà, Tinh vân, Cụm sao, Hố đen*).
- **Tìm sao / Thiên thể / Chòm sao**: Chọn mục tiêu bất kỳ → app chỉ hướng quay trái/phải, ngẩng lên/hạ xuống và vẽ mũi tên dẫn đường + nối nét chòm sao.
- **Khóa góc & Reset CB**: Bộ lọc làm mượt cảm biến chống rung, khóa khung hình khi cố định máy, reset la bàn khi nhiễu từ.
- **Cam Pro**: Điều chỉnh Zoom (kèm chụm/phóng 2 ngón), EV (bù sáng), và phơi sáng tay (**ISO + Tốc độ màn trập**).

---

## Python Prototype & Catalog Builder

Prototype Python project: download a magnitude-limited subset of **Gaia DR3** once, store it locally, then calculate which catalog stars are geometrically above the observer's horizon for any supplied location and time. The prediction step is offline.

> Scope: this first version answers **“which stars in my local catalog are above the geometric horizon?”** It does not yet answer “which stars can my eyes/phone camera actually detect?” Those depend on sky brightness, clouds, extinction, camera exposure, lens and sensor characteristics.

## 1. Project files

```text
star_sky_offline/
├── README.md
├── requirements.txt
├── download_catalog.py
├── predict_visible_stars.py
└── data/                         # created by download step
    ├── gaia_dr3_g_le_8.csv
    └── gaia_dr3_g_le_8.npz
```

- `download_catalog.py`: queries Gaia DR3 and creates both a human-readable CSV and a compact NumPy archive.
- `predict_visible_stars.py`: loads only the local NPZ file, computes star positions and exports stars above the horizon.

## 2. Environment setup

Python 3.10–3.12 is recommended.

```bash
python -m venv .venv
```

Windows PowerShell:

```powershell
.\.venv\Scripts\Activate.ps1
python -m pip install --upgrade pip
pip install -r requirements.txt
```

If PowerShell blocks activation, use the environment's interpreter directly:

```powershell
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
```

Linux/macOS:

```bash
source .venv/bin/activate
python -m pip install --upgrade pip
pip install -r requirements.txt
```

## 3. Download and prepare the star data (requires Internet once)

The source is the public Gaia DR3 `gaiadr3.gaia_source` table. The script requests only these columns:

- `source_id`: Gaia source identifier
- `ra`, `dec`: ICRS coordinates in degrees
- `ref_epoch`: reference epoch (Gaia DR3 astrometry is generally at J2016.0)
- `pmra`, `pmdec`: proper motion in milliarcseconds/year; `pmra` is μα cos(dec)
- `phot_g_mean_mag`: Gaia G-band magnitude

Default download: Gaia G magnitude <= 8. A smaller magnitude is brighter. This is a deliberately manageable starter catalog, not all 1.8 billion Gaia sources and not a complete naked-eye visibility model.

```bash
python download_catalog.py --max-mag 8 --out-dir data
```

You can make a smaller test catalog:

```bash
python download_catalog.py --max-mag 6 --out-dir data
```

Or request a larger catalog (more rows, download time, disk and RAM):

```bash
python download_catalog.py --max-mag 12 --out-dir data
```

The query is asynchronous because catalog queries can return more than the small synchronous-query limit. The script writes a CSV for inspection and a compressed NPZ for fast local loading. Downloading requires Internet; prediction does not.

## 4. Run a prediction

Example: Ho Chi Minh City, 13 December 2026 at 21:00 local time (UTC+7).

```bash
python predict_visible_stars.py \
  --catalog data/gaia_dr3_g_le_8.npz \
  --lat 10.8231 \
  --lon 106.6297 \
  --height 10 \
  --datetime "2026-12-13T21:00:00+07:00" \
  --min-altitude 0 \
  --output output/hcm_2026-12-13_2100.csv
```

PowerShell accepts the same command on one line, or use backticks for line continuation:

```powershell
python .\predict_visible_stars.py `
  --catalog .\data\gaia_dr3_g_le_8.npz `
  --lat 10.8231 `
  --lon 106.6297 `
  --height 10 `
  --datetime "2026-12-13T21:00:00+07:00" `
  --min-altitude 0 `
  --output .\output\hcm_2026-12-13_2100.csv
```

The datetime **must include its UTC offset**. Examples:

- Vietnam: `2026-12-13T21:00:00+07:00`
- UTC: `2026-12-13T14:00:00+00:00`

Longitude convention: east is positive; west is negative. Latitude north is positive; south is negative.

Optional filters:

```bash
# Only stars higher than 10 degrees above the horizon
python predict_visible_stars.py --lat 10.8231 --lon 106.6297 \
  --datetime "2026-12-13T21:00:00+07:00" --min-altitude 10

# Further restrict to Gaia G <= 6 (bright subset)
python predict_visible_stars.py --lat 10.8231 --lon 106.6297 \
  --datetime "2026-12-13T21:00:00+07:00" --max-mag 6
```

The output CSV contains Gaia source ID, propagated RA/Dec, azimuth, altitude and Gaia G magnitude. Azimuth is measured clockwise from true north: north=0°, east=90°, south=180°, west=270°. Altitude=0° is the geometric horizon; positive values are above it.

## 5. What the calculation does

1. Reads the local Gaia subset; no web request is made by the prediction script.
2. Starts from Gaia DR3 ICRS coordinates and proper motions at J2016.0.
3. Propagates angular proper motion to the requested observation time using `SkyCoord.apply_space_motion()`.
4. Transforms ICRS coordinates to the observer's `AltAz` frame using location and UTC observation time.
5. Uses `pressure=0` to disable atmospheric refraction, then keeps stars with altitude greater than `--min-altitude`.
6. Sorts the results by altitude, highest first.

Astropy IERS automatic downloads are disabled in the prediction script so it can run offline. It therefore uses the IERS data bundled with the installed Astropy version. For a future high-precision release, package a refreshed IERS Earth-orientation table with the app and explicitly manage its validity.

## 6. Important limitations (read before interpreting results)

- **Catalog limit:** only stars included in the downloaded magnitude-limited Gaia subset can be returned. Increasing `--max-mag` increases coverage and resource requirements.
- **Magnitude:** Gaia G is not identical to Johnson V or a phone camera's detection threshold. `G <= 8` is a catalog selection, not a promise that all returned stars are visible.
- **Horizon vs visibility:** altitude > 0 means geometrically above the ideal horizon. Buildings, trees, mountains, haze, clouds and atmospheric extinction are not modeled. Use e.g. `--min-altitude 10` to avoid the very low horizon region.
- **Astrometry:** this prototype propagates proper motion but omits parallax, radial velocity/perspective acceleration, annual aberration, solar-system deflection and atmospheric refraction. It is suitable for a first star-map prototype, not precision astrometry.
- **Bright-star names:** Gaia `source_id` is an identifier, not a familiar name such as Sirius. A separate cross-match/name table (e.g. Hipparcos / SIMBAD) can be added later.
- **Not planets:** Gaia's stellar catalog is not the right source for planets, the Sun or the Moon. Add an offline planetary ephemeris such as a suitable JPL ephemeris in a later phase.
- **Time correctness:** always supply the correct local time and UTC offset. A wrong timezone produces a wrong sky.

## 7. Suggested next improvements

1. Cross-match bright Gaia sources with Hipparcos/Tycho to attach familiar star names.
2. Add parallax and, where available, radial velocity for more complete space-motion propagation.
3. Add a visibility model using sky brightness, extinction, altitude and camera exposure parameters.
4. Add HEALPix indexing if the catalog grows large, so only relevant sky regions need to be processed.
5. Add tests against known planetarium/ephemeris outputs for selected locations and times.
6. When moving to Android, port the calculation core to C++/JNI or implement a compact native engine; keep the catalog in a binary/SQLite format.

## 8. References

- Gaia Archive: https://gea.esac.esa.int/archive/
- Gaia DR3 documentation: https://www.cosmos.esa.int/web/gaia/dr3
- Astroquery Gaia TAP documentation: https://astroquery.readthedocs.io/en/latest/gaia/gaia.html
- Astropy coordinate transformations: https://docs.astropy.org/en/stable/coordinates/
- Astropy `SkyCoord.apply_space_motion`: https://docs.astropy.org/en/stable/api/astropy.coordinates.SkyCoord.html

Please acknowledge ESA and the Gaia mission when redistributing derived Gaia data/products, and check the current Gaia Archive data-use terms for your intended distribution.
