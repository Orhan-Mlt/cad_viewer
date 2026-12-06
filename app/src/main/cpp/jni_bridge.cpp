// Kotlin <-> C++ çekirdek köprüsü
#include <jni.h>
#include <android/log.h>

#include <string>
#include <vector>

#include "cadcore/Document.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "CadCore", __VA_ARGS__)

using cad::Document;

static Document* D(jlong h) { return reinterpret_cast<Document*>(h); }

static jstring jstr(JNIEnv* env, const std::string& s) {
  // Değiştirilmiş UTF-8 sorunlarını önlemek için byte[] üzerinden String oluştur
  jbyteArray arr = env->NewByteArray((jsize)s.size());
  env->SetByteArrayRegion(arr, 0, (jsize)s.size(), reinterpret_cast<const jbyte*>(s.data()));
  jclass strCls = env->FindClass("java/lang/String");
  jmethodID ctor = env->GetMethodID(strCls, "<init>", "([BLjava/lang/String;)V");
  jstring enc = env->NewStringUTF("UTF-8");
  jstring res = (jstring)env->NewObject(strCls, ctor, arr, enc);
  env->DeleteLocalRef(arr);
  env->DeleteLocalRef(enc);
  env->DeleteLocalRef(strCls);
  return res;
}

static cad::Entity entFrom(JNIEnv* env, jdoubleArray a) {
  cad::Entity e;
  if (!a || env->GetArrayLength(a) < 6) return e;
  double v[6];
  env->GetDoubleArrayRegion(a, 0, 6, v);
  e.instance = (int)v[0];
  e.type = (int)v[1];
  e.index = (int)v[2];
  e.p[0] = v[3];
  e.p[1] = v[4];
  e.p[2] = v[5];
  return e;
}

extern "C" {

JNIEXPORT jlong JNICALL Java_com_orhan_cadviewer_NativeCore_create(JNIEnv*, jclass) {
  return reinterpret_cast<jlong>(new Document());
}

JNIEXPORT void JNICALL Java_com_orhan_cadviewer_NativeCore_setTempDir(JNIEnv* env, jclass, jstring dir) {
  const char* p = env->GetStringUTFChars(dir, nullptr);
  Document::setTempDir(p);
  env->ReleaseStringUTFChars(dir, p);
}
JNIEXPORT jboolean JNICALL Java_com_orhan_cadviewer_NativeCore_hasDwg(JNIEnv*, jclass) { return Document::hasDwg(); }

JNIEXPORT void JNICALL Java_com_orhan_cadviewer_NativeCore_destroy(JNIEnv*, jclass, jlong h) { delete D(h); }

JNIEXPORT jboolean JNICALL Java_com_orhan_cadviewer_NativeCore_load(JNIEnv* env, jclass, jlong h, jstring path) {
  const char* p = env->GetStringUTFChars(path, nullptr);
  std::string sp(p);
  env->ReleaseStringUTFChars(path, p);
  bool ok = D(h)->load(sp);
  LOGI("load %s -> %d (okuma %.2fs, dönüştürme %.2fs, mesh %.2fs)", sp.c_str(), ok, D(h)->timeRead, D(h)->timeTransfer,
       D(h)->timeMesh);
  return ok;
}

JNIEXPORT jboolean JNICALL Java_com_orhan_cadviewer_NativeCore_saveCache(JNIEnv* env, jclass, jlong h, jstring path) {
  const char* p = env->GetStringUTFChars(path, nullptr);
  bool ok = D(h)->saveCache(p);
  env->ReleaseStringUTFChars(path, p);
  return ok;
}
JNIEXPORT jboolean JNICALL Java_com_orhan_cadviewer_NativeCore_loadCache(JNIEnv* env, jclass, jlong h, jstring path) {
  const char* p = env->GetStringUTFChars(path, nullptr);
  bool ok = D(h)->loadCache(p);
  env->ReleaseStringUTFChars(path, p);
  return ok;
}

JNIEXPORT void JNICALL Java_com_orhan_cadviewer_NativeCore_cancel(JNIEnv*, jclass, jlong h) { D(h)->cancel(); }
JNIEXPORT jdouble JNICALL Java_com_orhan_cadviewer_NativeCore_progress(JNIEnv*, jclass, jlong h) { return D(h)->progress(); }
JNIEXPORT jint JNICALL Java_com_orhan_cadviewer_NativeCore_phase(JNIEnv*, jclass, jlong h) { return D(h)->phase(); }
JNIEXPORT jstring JNICALL Java_com_orhan_cadviewer_NativeCore_error(JNIEnv* env, jclass, jlong h) {
  return jstr(env, D(h)->error());
}
JNIEXPORT jstring JNICALL Java_com_orhan_cadviewer_NativeCore_treeJson(JNIEnv* env, jclass, jlong h) {
  return jstr(env, D(h)->treeJson());
}
JNIEXPORT jstring JNICALL Java_com_orhan_cadviewer_NativeCore_textsJson(JNIEnv* env, jclass, jlong h) {
  return jstr(env, D(h)->textsJson());
}
JNIEXPORT jstring JNICALL Java_com_orhan_cadviewer_NativeCore_statsJson(JNIEnv* env, jclass, jlong h) {
  return jstr(env, D(h)->statsJson());
}

// which: 0 konum(float), 1 normal(float), 2 renk(rgba8), 3 indeks(uint32), 4 kenar(float)
JNIEXPORT jobject JNICALL Java_com_orhan_cadviewer_NativeCore_partBuffer(JNIEnv* env, jclass, jlong h, jint part, jint which) {
  auto& parts = D(h)->parts();
  if (part < 0 || part >= (jint)parts.size()) return nullptr;
  cad::PartMesh& m = parts[part];
  void* ptr = nullptr;
  size_t bytes = 0;
  switch (which) {
    case 0: ptr = m.pos.data(); bytes = m.pos.size() * sizeof(float); break;
    case 1: ptr = m.nrm.data(); bytes = m.nrm.size() * sizeof(float); break;
    case 2: ptr = m.col.data(); bytes = m.col.size(); break;
    case 3: ptr = m.idx.data(); bytes = m.idx.size() * sizeof(uint32_t); break;
    case 4: ptr = m.edgePos.data(); bytes = m.edgePos.size() * sizeof(float); break;
    default: return nullptr;
  }
  if (!ptr || bytes == 0) return nullptr;
  return env->NewDirectByteBuffer(ptr, (jlong)bytes);
}

JNIEXPORT void JNICALL Java_com_orhan_cadviewer_NativeCore_releaseRenderData(JNIEnv*, jclass, jlong h, jint part) {
  D(h)->releaseRenderData(part);
}

// ray: ox,oy,oz,dx,dy,dz ; params: pixelTol, orthoWpp, perspK, filter ; clip: null ya da 4 değer
JNIEXPORT jdoubleArray JNICALL Java_com_orhan_cadviewer_NativeCore_pick(JNIEnv* env, jclass, jlong h, jdoubleArray ray,
                                                                        jdoubleArray params, jbooleanArray pickable,
                                                                        jdoubleArray clip, jfloatArray offsets) {
  cad::PickParams pp;
  double r[6], p[4];
  env->GetDoubleArrayRegion(ray, 0, 6, r);
  env->GetDoubleArrayRegion(params, 0, 4, p);
  for (int k = 0; k < 3; ++k) {
    pp.origin[k] = r[k];
    pp.dir[k] = r[3 + k];
  }
  pp.pixelTol = p[0];
  pp.orthoWpp = p[1];
  pp.perspK = p[2];
  pp.filter = (int)p[3];
  std::vector<uint8_t> mask;
  if (pickable) {
    jsize n = env->GetArrayLength(pickable);
    mask.resize(n);
    env->GetBooleanArrayRegion(pickable, 0, n, reinterpret_cast<jboolean*>(mask.data()));
    if ((size_t)n >= D(h)->instances().size()) pp.pickable = mask.data();
  }
  if (clip && env->GetArrayLength(clip) >= 4) {
    pp.clip = true;
    env->GetDoubleArrayRegion(clip, 0, 4, pp.clipPlane);
  }
  std::vector<float> offs;
  if (offsets && (size_t)env->GetArrayLength(offsets) >= 3 * D(h)->instances().size()) {
    offs.resize(env->GetArrayLength(offsets));
    env->GetFloatArrayRegion(offsets, 0, (jsize)offs.size(), offs.data());
    pp.offsets = offs.data();
  }
  cad::Entity e;
  if (!D(h)->pick(pp, e)) return nullptr;
  double out[6] = {(double)e.instance, (double)e.type, (double)e.index, e.p[0], e.p[1], e.p[2]};
  jdoubleArray res = env->NewDoubleArray(6);
  env->SetDoubleArrayRegion(res, 0, 6, out);
  return res;
}

JNIEXPORT jfloatArray JNICALL Java_com_orhan_cadviewer_NativeCore_entityGeometry(JNIEnv* env, jclass, jlong h, jdoubleArray ent) {
  std::vector<float> g = D(h)->entityGeometry(entFrom(env, ent));
  jfloatArray res = env->NewFloatArray((jsize)g.size());
  if (!g.empty()) env->SetFloatArrayRegion(res, 0, (jsize)g.size(), g.data());
  return res;
}

JNIEXPORT jstring JNICALL Java_com_orhan_cadviewer_NativeCore_info(JNIEnv* env, jclass, jlong h, jdoubleArray ent) {
  return jstr(env, D(h)->infoJson(entFrom(env, ent)));
}

JNIEXPORT jstring JNICALL Java_com_orhan_cadviewer_NativeCore_measure(JNIEnv* env, jclass, jlong h, jdoubleArray a, jdoubleArray b) {
  return jstr(env, D(h)->measureJson(entFrom(env, a), entFrom(env, b)));
}

JNIEXPORT jstring JNICALL Java_com_orhan_cadviewer_NativeCore_instanceProps(JNIEnv* env, jclass, jlong h, jint inst) {
  return jstr(env, D(h)->instancePropsJson(inst));
}

}  // extern "C"
