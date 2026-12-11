# Utilitas CLI berbasis PyMuPDF untuk merender setiap halaman PDF menjadi gambar JPG terpisah.
# Dipanggil oleh publish.js (upload PDF admin) dan scripts/publish-book.js, lalu mencetak total halaman ke stdout.
import sys
from pathlib import Path

import pymupdf


# Buka PDF tanpa sandi, skalakan tiap halaman (maks 2.1x atau sisi terpanjang 1800px), lalu simpan sebagai JPG RGB kualitas 82.
def render(source: Path, output: Path) -> int:
    with pymupdf.open(source) as document:
        if not document.is_pdf or document.needs_pass:
            raise ValueError("Use an unencrypted PDF.")
        for index, page in enumerate(document, 1):
            scale = min(2.1, 1800 / max(page.rect.width, page.rect.height))
            raster = page.get_pixmap(matrix=pymupdf.Matrix(scale, scale), colorspace=pymupdf.csRGB)
            raster.save(str(output / f"{index}.jpg"), jpg_quality=82)
        return document.page_count


if __name__ == "__main__":
    print(render(Path(sys.argv[1]), Path(sys.argv[2])))
