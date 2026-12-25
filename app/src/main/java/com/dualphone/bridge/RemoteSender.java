package com.dualphone.bridge;

/**
 * Saluran kirim input dari HP 1 ke HP 2. Semua koordinat ternormalisasi 0..1 relatif ke
 * layar HP 1 SAAT INI, sehingga tahan beda resolusi, DPI, dan orientasi.
 */
interface RemoteSender {
    boolean isReady();

    boolean pointerDown(float normX, float normY);

    boolean pointerMove(float normX, float normY);

    boolean pointerUp(float normX, float normY);

    /** deltaNotches positif = scroll ke bawah. */
    boolean scroll(float normX, float normY, float deltaNotches);

    boolean keyText(String text);

    boolean keySpecial(byte code);

    /** Tombol fisik beserta meta (Ctrl/Shift/Alt) untuk shortcut dan tombol non-huruf. */
    boolean keyEvent(int keyCode, int metaState);
}
