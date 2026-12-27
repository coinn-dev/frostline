//! DeepFilterNet3 (Hendrik Schröter, MIT/Apache-2.0) for Frostline: takes the noise out of a voice, 10 ms of 48 kHz at a time.
use df::tract::{DfParams, DfTract, RuntimeParams};
use jni_sys::{jbyteArray, jclass, jfloat, jint, jlong, jshort, jshortArray, JNIEnv};
use ndarray::{ArrayView2, ArrayViewMut2};
use std::panic::{catch_unwind, AssertUnwindSafe};

const F: usize = 480;

struct Clean { net: DfTract, keep: f32 }

/// model: DeepFilterNet3_onnx.tar.gz. Slow (seconds on a watch). 0 if it can't be used.
#[no_mangle]
pub unsafe extern "C" fn Java_com_frostline_radio_DeepLib_create(e: *mut JNIEnv, _c: jclass, model: jbyteArray) -> jlong {
    let f = &**e;
    let n = f.GetArrayLength.unwrap()(e, model) as usize;
    let mut b = vec![0i8; n];
    f.GetByteArrayRegion.unwrap()(e, model, 0, n as jint, b.as_mut_ptr());
    let b: Vec<u8> = b.into_iter().map(|v| v as u8).collect();
    catch_unwind(|| {
        let p = RuntimeParams::default_with_ch(1).with_atten_lim(100.).with_thresholds(-15., 35., 35.);
        let net = DfTract::new(DfParams::from_bytes(&b).ok()?, &p).ok()?;
        if net.hop_size != F { return None; }
        Some(Box::into_raw(Box::new(Clean { net, keep: 0. })) as jlong)
    }).ok().flatten().unwrap_or(0)
}

/// Cleans 480 samples in place; the answer comes 30 ms late. keep: how much of the untouched sound stays, 0 to 1.
/// Returns false if something broke; pcm is then as it was.
#[no_mangle]
pub unsafe extern "C" fn Java_com_frostline_radio_DeepLib_clean(e: *mut JNIEnv, _c: jclass, h: jlong, pcm: jshortArray, keep: jfloat) -> u8 {
    let f = &**e;
    if h == 0 || (f.GetArrayLength.unwrap()(e, pcm) as usize) < F { return 0; }
    let k = &mut *(h as *mut Clean);
    let mut p = [0 as jshort; F];
    let (mut x, mut y) = ([0f32; F], [0f32; F]);
    f.GetShortArrayRegion.unwrap()(e, pcm, 0, F as jint, p.as_mut_ptr());
    for (x, v) in x.iter_mut().zip(p) { *x = v as f32 / 32768.; }
    let ok = catch_unwind(AssertUnwindSafe(|| {
        if keep != k.keep {
            k.net.set_atten_lim(if keep <= 0.001 { 100. } else { -20. * keep.min(0.99).log10() });
            k.keep = keep;
        }
        k.net.process(ArrayView2::from_shape((1, F), &x[..]).unwrap(), ArrayViewMut2::from_shape((1, F), &mut y[..]).unwrap()).is_ok()
    })).unwrap_or(false);
    if !ok { return 0; }
    for (v, y) in p.iter_mut().zip(y) { *v = (y * 32768.).round().clamp(-32768., 32767.) as jshort; }
    f.SetShortArrayRegion.unwrap()(e, pcm, 0, F as jint, p.as_ptr());
    1
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_frostline_radio_DeepLib_free(_e: *mut JNIEnv, _c: jclass, h: jlong) {
    if h != 0 { drop(Box::from_raw(h as *mut Clean)); }
}
