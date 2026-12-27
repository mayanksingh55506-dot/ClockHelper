package com.helper.clocksuite;

import android.app.admin.DevicePolicyManager;
import android.content.Context;
import android.os.Bundle;
import android.provider.Telephony;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;

public class MainActivity extends AppCompatActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView tv = new TextView(this);
        tv.setPadding(48, 64, 48, 48);
        tv.setTextSize(16f);

        DevicePolicyManager dpm = (DevicePolicyManager) getSystemService(Context.DEVICE_POLICY_SERVICE);
        boolean isOwner = dpm != null && dpm.isDeviceOwnerApp(getPackageName());
        String defaultSms = Telephony.Sms.getDefaultSmsPackage(this);

        StringBuilder sb = new StringBuilder();
        sb.append("ClockHelper Suite (Non-Root)\n\n");
        sb.append("Device Owner Active: ").append(isOwner ? "YES" : "NO").append("\n");
        sb.append("Default SMS App: ").append(defaultSms).append("\n");
        sb.append("External Files Dir: ").append(getExternalFilesDir(null)).append("\n\n");
        sb.append("Ready for ADB automation commands.");

        tv.setText(sb.toString());
        setContentView(tv);
    }
}
