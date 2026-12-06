/* DWG -> DXF dönüştürücü (LibreDWG, GPLv3). Sadece CADCORE_DWG açıkken derlenir. */
#include "config.h"
#include <stdio.h>
#include <string.h>
#include "dwg.h"
#include "bits.h"
#include "out_dxf.h"

int cad_dwg_to_dxf(const char *in, const char *out, char *err, int errlen)
{
  Dwg_Data dwg;
  Bit_Chain dat;
  int e;
  memset(&dwg, 0, sizeof(dwg));
  memset(&dat, 0, sizeof(dat));
  dwg.opts = 0;
  e = dwg_read_file(in, &dwg);
  if (e >= DWG_ERR_CRITICAL) {
    snprintf(err, errlen, "DWG dosyası okunamadı (hata 0x%x). Desteklenmeyen sürüm olabilir.", e);
    dwg_free(&dwg);
    return -1;
  }
  dat.version = dwg.header.version;
  dat.from_version = dwg.header.from_version;
  dat.fh = fopen(out, "wb");
  if (!dat.fh) {
    snprintf(err, errlen, "Geçici dosya yazılamadı.");
    dwg_free(&dwg);
    return -1;
  }
  e = dwg_write_dxf(&dat, &dwg);
  fclose(dat.fh);
  dwg_free(&dwg);
  if (e >= DWG_ERR_CRITICAL) {
    snprintf(err, errlen, "DWG dönüştürülemedi (hata 0x%x).", e);
    return -1;
  }
  return 0;
}
