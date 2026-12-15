package com.thinkoff.tensorfold;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.drawable.Drawable;
import android.os.Bundle;

/**
 * TensorFold Connect's permission prompt. Another app calls startActivityForResult with the action
 * app.localfrontier.connect.REQUEST_ACCESS; Android tells this screen which app asked (getCallingPackage), and the
 * prompt names that app. On Allow the result carries the app's key, the API's base URL and the model id.
 */
public class ConnectAccessActivity extends Activity {
    static final String EXTRA_KEY = "api_key", EXTRA_BASE_URL = "base_url", EXTRA_MODEL = "model", EXTRA_ERROR = "error";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        String caller = getCallingPackage();
        if (caller == null || caller.equals(getPackageName())) {
            finishWith(RESULT_CANCELED, new Intent().putExtra(EXTRA_ERROR,
                    "Start this with startActivityForResult, so " + AppInfo.APP_NAME + " can see which app is asking."));
            return;
        }
        String name = ConnectGrants.label(this, caller);
        Drawable icon = null;
        try {
            icon = getPackageManager().getApplicationIcon(caller);
        } catch (Exception ignored) {
            // No icon: the prompt shows the name only.
        }
        boolean installed = EngineSetup.modelPath(this) != null && new java.io.File(EngineSetup.modelPath(this)).isDirectory();
        String message = name + " (" + caller + ") wants to send questions to the model on this phone and get its answers.\n\n"
                + "Everything stays on the phone. You can remove access in " + AppInfo.APP_NAME + " > Settings > Connected apps."
                + (installed ? "" : "\n\nThe model is not downloaded yet: open " + AppInfo.APP_NAME + " to download it first.");
        AlertDialog.Builder dialog = new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Allow " + name + " to use " + AppInfo.APP_NAME + "?")
                .setMessage(message)
                .setPositiveButton("Allow", (d, w) -> {
                    String key = ConnectGrants.grant(this, caller);
                    finishWith(RESULT_OK, new Intent()
                            .putExtra(EXTRA_KEY, key)
                            .putExtra(EXTRA_BASE_URL, "http://127.0.0.1:" + ConnectServer.PORT + "/v1")
                            .putExtra(EXTRA_MODEL, ConnectServer.MODEL_ID));
                })
                .setNegativeButton("Don't allow", (d, w) -> finishWith(RESULT_CANCELED, new Intent().putExtra(EXTRA_ERROR, "denied")))
                .setOnCancelListener(d -> finishWith(RESULT_CANCELED, new Intent().putExtra(EXTRA_ERROR, "denied")));
        if (icon != null) dialog.setIcon(icon);
        dialog.show();
    }

    private void finishWith(int code, Intent data) {
        setResult(code, data);
        finish();
    }
}
