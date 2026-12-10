package com.chessvision;

import android.app.Activity;
import android.media.projection.MediaProjectionManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public class MainActivity extends Activity {
    private static final int CAPTURE_REQUEST = 4107;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(28, 48, 28, 28);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(0xFF101116);

        TextView title = new TextView(this);
        title.setText("CHESS VISION");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(28);
        title.setGravity(Gravity.CENTER);
        root.addView(title, new LinearLayout.LayoutParams(-1, -2));

        TextView status = new TextView(this);
        status.setText("Android prototype\n\nScreen capture permission is the first setup step. Board recognition and Stockfish analysis are not implemented yet.");
        status.setTextColor(0xFFB8BBC5);
        status.setTextSize(16);
        status.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(-1, -2);
        statusParams.topMargin = 32;
        root.addView(status, statusParams);

        Button capture = new Button(this);
        capture.setText("Enable screen capture");
        LinearLayout.LayoutParams buttonParams = new LinearLayout.LayoutParams(-1, -2);
        buttonParams.topMargin = 32;
        root.addView(capture, buttonParams);
        capture.setOnClickListener(v -> requestCapture());

        setContentView(root);
    }

    private void requestCapture() {
        MediaProjectionManager manager =
            (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        startActivityForResult(manager.createScreenCaptureIntent(), CAPTURE_REQUEST);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == CAPTURE_REQUEST) {
            TextView message = new TextView(this);
            message.setText(resultCode == RESULT_OK
                ? "Screen capture permission granted for this session."
                : "Screen capture permission was not granted.");
            message.setTextColor(0xFFFFFFFF);
            message.setTextSize(14);
            message.setPadding(20, 20, 20, 20);
            ((LinearLayout) findViewById(android.R.id.content).getRootView()).addView(message);
        }
    }
}
