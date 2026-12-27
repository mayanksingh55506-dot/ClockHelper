package com.helper.clocksuite;

import android.Manifest;
import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentProviderOperation;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.provider.Settings;
import android.provider.Telephony;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

public class CommandReceiver extends BroadcastReceiver {
    private static final String TAG = "ClockHelperCmd";

    public static final String ACTION_PING = "com.helper.clocksuite.PING";
    public static final String ACTION_SET_TIME = "com.helper.clocksuite.SET_TIME";
    public static final String ACTION_RESTORE_TIME = "com.helper.clocksuite.RESTORE_TIME";
    public static final String ACTION_GRANT_SELF_PERMS = "com.helper.clocksuite.GRANT_SELF_PERMS";
    public static final String ACTION_IMPORT_CONTACTS = "com.helper.clocksuite.IMPORT_CONTACTS";
    public static final String ACTION_IMPORT_CALLLOGS = "com.helper.clocksuite.IMPORT_CALLLOGS";
    public static final String ACTION_IMPORT_SMS = "com.helper.clocksuite.IMPORT_SMS";
    public static final String ACTION_CLEAR_DEVICE_OWNER = "com.helper.clocksuite.CLEAR_DEVICE_OWNER";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        final String action = intent.getAction();
        final String reqId = intent.getStringExtra("req_id");
        final PendingResult pendingResult = goAsync();

        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                handleAction(context.getApplicationContext(), action, intent, reqId);
            } catch (Exception e) {
                Log.e(TAG, "Error handling " + action, e);
                writeResult(context, action, reqId, false, "Exception: " + e.getMessage(), 0);
            } finally {
                pendingResult.finish();
            }
        });
    }

    private void handleAction(Context ctx, String action, Intent intent, String reqId) throws Exception {
        DevicePolicyManager dpm = (DevicePolicyManager) ctx.getSystemService(Context.DEVICE_POLICY_SERVICE);
        ComponentName admin = new ComponentName(ctx, AdminReceiver.class);
        boolean isOwner = dpm != null && dpm.isDeviceOwnerApp(ctx.getPackageName());

        if (ACTION_PING.equals(action)) {
            String defSms = Telephony.Sms.getDefaultSmsPackage(ctx);
            int simCount = getActivePhoneAccounts(ctx).size();
            writeResult(ctx, action, reqId, true, "isOwner=" + isOwner + ",defaultSms=" + defSms + ",sims=" + simCount, 0);
            return;
        }

        if (ACTION_SET_TIME.equals(action)) {
            if (!isOwner) {
                writeResult(ctx, action, reqId, false, "Not Device Owner", 0);
                return;
            }
            long epochMs = intent.getLongExtra("epoch_ms", -1L);
            if (epochMs <= 0) {
                String msStr = intent.getStringExtra("epoch_ms_str");
                if (msStr != null) epochMs = Long.parseLong(msStr);
            }
            String tz = intent.getStringExtra("tz");
            if (tz == null || tz.isEmpty()) tz = "Asia/Kolkata";

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                dpm.setAutoTimeEnabled(admin, false);
                dpm.setAutoTimeZoneEnabled(admin, false);
            } else {
                dpm.setGlobalSetting(admin, Settings.Global.AUTO_TIME, "0");
                dpm.setGlobalSetting(admin, Settings.Global.AUTO_TIME_ZONE, "0");
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                dpm.setTimeZone(admin, tz);
                boolean ok = dpm.setTime(admin, epochMs);
                writeResult(ctx, action, reqId, ok, "setTime=" + ok + ",now=" + System.currentTimeMillis(), 1);
            } else {
                writeResult(ctx, action, reqId, false, "Android 9+ required for setTime", 0);
            }
            return;
        }

        if (ACTION_RESTORE_TIME.equals(action)) {
            if (!isOwner) {
                writeResult(ctx, action, reqId, false, "Not Device Owner", 0);
                return;
            }
            long epochMs = intent.getLongExtra("epoch_ms", -1L);
            if (epochMs <= 0) {
                String msStr = intent.getStringExtra("epoch_ms_str");
                if (msStr != null) epochMs = Long.parseLong(msStr);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && epochMs > 0) {
                dpm.setTimeZone(admin, "Asia/Kolkata");
                dpm.setTime(admin, epochMs);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                dpm.setAutoTimeEnabled(admin, true);
                dpm.setAutoTimeZoneEnabled(admin, true);
            } else {
                dpm.setGlobalSetting(admin, Settings.Global.AUTO_TIME, "1");
                dpm.setGlobalSetting(admin, Settings.Global.AUTO_TIME_ZONE, "1");
            }
            writeResult(ctx, action, reqId, true, "restored,now=" + System.currentTimeMillis(), 1);
            return;
        }

        if (ACTION_GRANT_SELF_PERMS.equals(action)) {
            if (!isOwner) {
                writeResult(ctx, action, reqId, false, "Not Device Owner", 0);
                return;
            }
            String[] perms = new String[]{
                Manifest.permission.READ_CONTACTS,
                Manifest.permission.WRITE_CONTACTS,
                Manifest.permission.READ_CALL_LOG,
                Manifest.permission.WRITE_CALL_LOG,
                Manifest.permission.READ_PHONE_STATE,
                Manifest.permission.READ_SMS,
                Manifest.permission.RECEIVE_SMS,
                Manifest.permission.SEND_SMS
            };
            int granted = 0;
            for (String p : perms) {
                boolean g = dpm.setPermissionGrantState(
                    admin,
                    ctx.getPackageName(),
                    p,
                    DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
                );
                if (g) granted++;
            }
            writeResult(ctx, action, reqId, true, "granted=" + granted + "/" + perms.length, granted);
            return;
        }

        if (ACTION_IMPORT_CONTACTS.equals(action)) {
            String filename = intent.getStringExtra("file");
            if (filename == null || filename.isEmpty()) filename = "contacts.json";
            int count = importContacts(ctx, filename);
            deleteTempFile(ctx, filename);
            writeResult(ctx, action, reqId, true, "contacts_inserted=" + count, count);
            return;
        }

        if (ACTION_IMPORT_CALLLOGS.equals(action)) {
            String filename = intent.getStringExtra("file");
            if (filename == null || filename.isEmpty()) filename = "calllogs.json";
            int simAccounts = getActivePhoneAccounts(ctx).size();
            int count = importCallLogs(ctx, filename);
            deleteTempFile(ctx, filename);
            writeResult(ctx, action, reqId, true, "calllogs_inserted=" + count + ",active_sims=" + simAccounts, count);
            return;
        }

        if (ACTION_IMPORT_SMS.equals(action)) {
            String filename = intent.getStringExtra("file");
            if (filename == null || filename.isEmpty()) filename = "sms.json";
            int count = importSms(ctx, filename);
            deleteTempFile(ctx, filename);
            writeResult(ctx, action, reqId, true, "sms_inserted=" + count, count);
            return;
        }

        if (ACTION_CLEAR_DEVICE_OWNER.equals(action)) {
            if (isOwner) {
                dpm.clearDeviceOwnerApp(ctx.getPackageName());
                writeResult(ctx, action, reqId, true, "Device owner cleared", 1);
            } else {
                writeResult(ctx, action, reqId, true, "Already not device owner", 0);
            }
        }
    }

    private List<PhoneAccountHandle> getActivePhoneAccounts(Context ctx) {
        List<PhoneAccountHandle> list = new ArrayList<>();
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                TelecomManager tm = (TelecomManager) ctx.getSystemService(Context.TELECOM_SERVICE);
                if (tm != null) {
                    List<PhoneAccountHandle> accounts = tm.getCallCapablePhoneAccounts();
                    if (accounts != null) {
                        list.addAll(accounts);
                    }
                }
            }
        } catch (SecurityException | RuntimeException e) {
            Log.w(TAG, "Unable to read active SIM phone accounts: " + e.getMessage());
        }
        return list;
    }

    private String readJsonFile(Context ctx, String filename) throws Exception {
        File dir = ctx.getExternalFilesDir(null);
        File file = new File(dir, filename);
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line);
            }
        }
        return sb.toString();
    }

    private void deleteTempFile(Context ctx, String filename) {
        try {
            File dir = ctx.getExternalFilesDir(null);
            if (dir != null && filename != null && !filename.equals("last_result.json")) {
                File f = new File(dir, filename);
                if (f.exists()) f.delete();
            }
        } catch (Exception ignored) {
        }
    }

    private int importContacts(Context ctx, String filename) throws Exception {
        JSONArray arr = new JSONArray(readJsonFile(ctx, filename));
        int inserted = 0;
        ArrayList<ContentProviderOperation> ops = new ArrayList<>();

        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.getJSONObject(i);
            String name = obj.optString("name", "").trim();
            if (name.isEmpty()) continue;

            List<String> phoneList = new ArrayList<>();
            JSONArray phonesArr = obj.optJSONArray("phones");
            if (phonesArr != null && phonesArr.length() > 0) {
                for (int p = 0; p < phonesArr.length(); p++) {
                    String num = phonesArr.optString(p, "").trim();
                    if (!num.isEmpty()) phoneList.add(num);
                }
            } else {
                String single = obj.optString("phone", "").trim();
                if (!single.isEmpty()) phoneList.add(single);
            }
            if (phoneList.isEmpty()) continue;

            int rawIdx = ops.size();
            ops.add(ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                .build());

            ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, rawIdx)
                .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
                .build());

            for (int pIdx = 0; pIdx < phoneList.size(); pIdx++) {
                int phoneType = (pIdx == 0)
                    ? ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE
                    : ContactsContract.CommonDataKinds.Phone.TYPE_OTHER;
                ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, rawIdx)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phoneList.get(pIdx))
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, phoneType)
                    .build());
            }

            inserted++;

            if (ops.size() >= 180) {
                ctx.getContentResolver().applyBatch(ContactsContract.AUTHORITY, ops);
                ops.clear();
            }
        }
        if (!ops.isEmpty()) {
            ctx.getContentResolver().applyBatch(ContactsContract.AUTHORITY, ops);
        }
        return inserted;
    }

    private int importCallLogs(Context ctx, String filename) throws Exception {
        JSONArray arr = new JSONArray(readJsonFile(ctx, filename));
        List<PhoneAccountHandle> simAccounts = getActivePhoneAccounts(ctx);
        List<ContentValues> batch = new ArrayList<>();
        int inserted = 0;

        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.getJSONObject(i);
            ContentValues cv = new ContentValues();
            cv.put(CallLog.Calls.NUMBER, obj.optString("number", ""));
            cv.put(CallLog.Calls.TYPE, obj.optInt("type", CallLog.Calls.INCOMING_TYPE));
            cv.put(CallLog.Calls.DATE, obj.optLong("date", System.currentTimeMillis()));
            cv.put(CallLog.Calls.DURATION, obj.optLong("duration", 0L));
            cv.put(CallLog.Calls.NEW, 0);
            cv.put(CallLog.Calls.IS_READ, 1);

            if (!simAccounts.isEmpty()) {
                int simSlot = obj.optInt("sim_slot", 0);
                PhoneAccountHandle handle = (simSlot >= 0 && simSlot < simAccounts.size())
                    ? simAccounts.get(simSlot)
                    : simAccounts.get(0);
                if (handle != null && handle.getComponentName() != null) {
                    cv.put(CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME, handle.getComponentName().flattenToString());
                    cv.put(CallLog.Calls.PHONE_ACCOUNT_ID, handle.getId());
                }
            }

            batch.add(cv);

            if (batch.size() >= 200) {
                inserted += ctx.getContentResolver().bulkInsert(
                    CallLog.Calls.CONTENT_URI,
                    batch.toArray(new ContentValues[0])
                );
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            inserted += ctx.getContentResolver().bulkInsert(
                CallLog.Calls.CONTENT_URI,
                batch.toArray(new ContentValues[0])
            );
        }
        return inserted;
    }

    private int importSms(Context ctx, String filename) throws Exception {
        JSONArray arr = new JSONArray(readJsonFile(ctx, filename));
        List<ContentValues> batch = new ArrayList<>();
        int inserted = 0;

        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.getJSONObject(i);
            ContentValues cv = new ContentValues();
            long dt = obj.optLong("date", System.currentTimeMillis());
            cv.put(Telephony.Sms.ADDRESS, obj.optString("address", ""));
            cv.put(Telephony.Sms.BODY, obj.optString("body", ""));
            cv.put(Telephony.Sms.DATE, dt);
            cv.put(Telephony.Sms.DATE_SENT, dt);
            cv.put(Telephony.Sms.READ, obj.optInt("read", 1));
            cv.put(Telephony.Sms.SEEN, obj.optInt("read", 1));
            cv.put(Telephony.Sms.TYPE, obj.optInt("type", Telephony.Sms.MESSAGE_TYPE_INBOX));
            cv.put(Telephony.Sms.STATUS, Telephony.Sms.STATUS_NONE);
            batch.add(cv);

            if (batch.size() >= 150) {
                inserted += ctx.getContentResolver().bulkInsert(
                    Telephony.Sms.CONTENT_URI,
                    batch.toArray(new ContentValues[0])
                );
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            inserted += ctx.getContentResolver().bulkInsert(
                Telephony.Sms.CONTENT_URI,
                batch.toArray(new ContentValues[0])
            );
        }
        return inserted;
    }

    private void writeResult(Context ctx, String action, String reqId, boolean ok, String msg, int count) {
        try {
            JSONObject res = new JSONObject();
            res.put("action", action);
            res.put("req_id", reqId == null ? "" : reqId);
            res.put("ok", ok);
            res.put("message", msg);
            res.put("count", count);
            res.put("timestamp", System.currentTimeMillis());

            File dir = ctx.getExternalFilesDir(null);
            if (dir != null && !dir.exists()) dir.mkdirs();
            File out = new File(dir, "last_result.json");
            try (FileOutputStream fos = new FileOutputStream(out)) {
                fos.write(res.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            Log.e(TAG, "Failed writing result", e);
        }
    }
}
