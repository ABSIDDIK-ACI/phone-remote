package com.phoneremote.app;

import android.app.Activity;
import android.hardware.biometrics.*;
import android.os.*;
import javax.crypto.Cipher;

/** Shows the fingerprint prompt and hands back the cipher that it opened. */
final class Finger {
    interface WithCipher { void run(Cipher c) throws Exception; }

    static void ask(Activity a, String title, String text, Cipher c, WithCipher ok, Runnable no) {
        BiometricPrompt.Builder b = new BiometricPrompt.Builder(a).setTitle(Say.t(a, title)).setSubtitle(Say.t(a, text))
            .setNegativeButton(Say.t(a, "Cancel"), a.getMainExecutor(), (d, w) -> no.run());
        if (Build.VERSION.SDK_INT >= 30) b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG);
        if (Build.VERSION.SDK_INT >= 29) b.setConfirmationRequired(false);
        b.build().authenticate(new BiometricPrompt.CryptoObject(c), new CancellationSignal(), a.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
            @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) {
                try { ok.run(r.getCryptoObject().getCipher()); } catch (Exception e) { no.run(); }
            }
            @Override public void onAuthenticationError(int code, CharSequence m) { no.run(); }
        });
    }
}
