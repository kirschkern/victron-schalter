package local.victronschalter;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

public final class LauncherEntryActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);

        // Die App bekommt eine eigene Aufgabe. Android darf den wechselnden Starteintrag schließen.
        Intent open = new Intent(Intent.ACTION_MAIN).setClass(this, MainActivity.class)
                .addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(open);
        finish();
    }
}
