package com.example.contactshare;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ContentProviderOperation;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.ContactsContract;
import android.util.SparseBooleanArray;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.UUID;

@SuppressLint("MissingPermission")
public class MainActivity extends Activity {

    static class Contact {
        String name = "";
        String nameFromN = "";
        ArrayList<String> phones = new ArrayList<>();
        ArrayList<String> emails = new ArrayList<>();
    }

    // PBAP: بروتوكول دفتر الهاتف في البلوتوث
    private static final UUID PBAP_UUID =
            UUID.fromString("0000112f-0000-1000-8000-00805f9b34fb");
    private static final byte[] PBAP_TARGET = {
            0x79, 0x61, 0x35, (byte) 0xf0, (byte) 0xf0, (byte) 0xc5, 0x11, (byte) 0xd8,
            0x09, 0x66, 0x08, 0x00, 0x20, 0x0c, (byte) 0x9a, 0x66};

    private BluetoothAdapter bt;
    private final ArrayList<BluetoothDevice> devices = new ArrayList<>();
    private final ArrayList<String> deviceLabels = new ArrayList<>();
    private ArrayAdapter<String> deviceAdapter;
    private String pendingAddr = null;

    private final ArrayList<Contact> contacts = new ArrayList<>();
    private final ArrayList<String> contactLabels = new ArrayList<>();
    private ArrayAdapter<String> contactAdapter;
    private ListView contactList;

    // ---------------------------------------------------------------- UI

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        bt = bm.getAdapter();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        root.setPadding(dp(12), dp(12), dp(12), dp(12));

        root.addView(title("الخطوة 1: اتصل بالهاتف الآخر"));
        TextView hint1 = new TextView(this);
        hint1.setText("ابحث، ثم اضغط على الهاتف. إن لم يكن مقترنًا سيقترن أولًا، وبعدها تُجلب جهات الاتصال تلقائيًا.");
        root.addView(hint1);
        root.addView(row(
                button("اجعل هاتفي مرئيًا", v -> makeVisible()),
                button("ابحث عن أجهزة قريبة", v -> startSearch())));

        ListView deviceList = new ListView(this);
        deviceAdapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, deviceLabels);
        deviceList.setAdapter(deviceAdapter);
        deviceList.setOnItemClickListener((parent, view, position, id) -> {
            BluetoothDevice d = devices.get(position);
            if (d.getBondState() == BluetoothDevice.BOND_BONDED) {
                fetchContacts(d);
            } else {
                bt.cancelDiscovery();
                pendingAddr = d.getAddress();
                boolean ok = d.createBond();
                toast(ok ? "جارٍ الاقتران... وافق على الهاتفين" : "تعذر بدء الاقتران");
            }
        });
        root.addView(deviceList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(150)));

        root.addView(title("الخطوة 2: جهات الاتصال"));
        root.addView(row(
                button("فتح ملف VCF", v -> pickFiles()),
                button("تحديد الكل", v -> selectAll())));

        contactList = new ListView(this);
        contactList.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        contactAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_list_item_multiple_choice, contactLabels);
        contactList.setAdapter(contactAdapter);
        root.addView(contactList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(button("حفظ المحدد في هاتفي", v -> saveSelected()));

        setContentView(root);

        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothDevice.ACTION_FOUND);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        registerReceiver(receiver, f);

        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        try { unregisterReceiver(receiver); } catch (Exception ignored) { }
        if (bt != null && hasBtPerms()) bt.cancelDiscovery();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private TextView title(String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(18);
        t.setPadding(0, dp(10), 0, dp(4));
        return t;
    }

    private Button button(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout row(Button... buttons) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        for (Button b : buttons) {
            r.addView(b, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        return r;
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private void uiToast(String s) {
        runOnUiThread(() -> toast(s));
    }

    // --------------------------------------------------------- Bluetooth

    private String[] btPerms() {
        if (Build.VERSION.SDK_INT >= 31) {
            return new String[]{Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_ADVERTISE};
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    private boolean hasBtPerms() {
        for (String p : btPerms()) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    private boolean ensureBt() {
        if (bt == null) {
            toast("هذا الهاتف لا يدعم البلوتوث");
            return false;
        }
        if (!hasBtPerms()) {
            requestPermissions(btPerms(), 1);
            toast("اضغط سماح، ثم اضغط الزر مرة أخرى");
            return false;
        }
        if (!bt.isEnabled()) {
            startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
            return false;
        }
        return true;
    }

    private void makeVisible() {
        if (!ensureBt()) return;
        Intent i = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
        i.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 300);
        startActivity(i);
    }

    private void startSearch() {
        if (!ensureBt()) return;
        devices.clear();
        for (BluetoothDevice d : bt.getBondedDevices()) addDevice(d);
        refreshDeviceLabels();
        bt.cancelDiscovery();
        bt.startDiscovery();
        toast("جارٍ البحث لمدة 12 ثانية تقريبًا. اضغط على الهاتف المطلوب.");
    }

    private void addDevice(BluetoothDevice d) {
        for (BluetoothDevice x : devices) {
            if (x.getAddress().equals(d.getAddress())) return;
        }
        devices.add(d);
        refreshDeviceLabels();
    }

    private void refreshDeviceLabels() {
        deviceLabels.clear();
        for (BluetoothDevice d : devices) {
            String name = d.getName() == null ? "هاتف غير معروف" : d.getName();
            boolean paired = d.getBondState() == BluetoothDevice.BOND_BONDED;
            deviceLabels.add(name + "\n" + d.getAddress()
                    + (paired ? "   [مقترن - اضغط لجلب الجهات]" : "   (اضغط للاقتران)"));
        }
        deviceAdapter.notifyDataSetChanged();
    }

    @SuppressWarnings("deprecation")
    private BluetoothDevice getDevice(Intent i) {
        if (Build.VERSION.SDK_INT >= 33) {
            return i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice.class);
        }
        return i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
    }

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            BluetoothDevice d = getDevice(i);
            if (d == null) return;
            if (BluetoothDevice.ACTION_FOUND.equals(a)) {
                addDevice(d);
            } else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(a)) {
                int s = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR);
                if (s == BluetoothDevice.BOND_BONDED) {
                    toast("تم الاقتران بنجاح");
                    if (d.getAddress().equals(pendingAddr)) {
                        pendingAddr = null;
                        fetchContacts(d);
                    }
                } else if (s == BluetoothDevice.BOND_NONE) {
                    toast("فشل الاقتران أو تم إلغاؤه");
                }
                refreshDeviceLabels();
            }
        }
    };

    // ------------------------------------- جلب جهات الاتصال (PBAP / OBEX)

    private byte[] packet(int opcode, byte[] body) {
        int len = 3 + body.length;
        byte[] p = new byte[len];
        p[0] = (byte) opcode;
        p[1] = (byte) (len >> 8);
        p[2] = (byte) len;
        System.arraycopy(body, 0, p, 3, body.length);
        return p;
    }

    private byte[] readObex(DataInputStream in, int[] opOut) throws IOException {
        int op = in.readUnsignedByte();
        int len = in.readUnsignedShort();
        byte[] data = new byte[Math.max(0, len - 3)];
        in.readFully(data);
        opOut[0] = op;
        return data;
    }

    // يقرأ الهيدرز، يجمع محتوى الملف في body، ويرجع Connection ID (أو -1)
    private long parseHeaders(byte[] d, int off, ByteArrayOutputStream body) {
        long connId = -1;
        while (off < d.length) {
            int id = d[off] & 0xFF;
            int type = id & 0xC0;
            if (type == 0xC0) {
                if (off + 5 > d.length) break;
                if (id == 0xCB) {
                    connId = ((long) (d[off + 1] & 0xFF) << 24) | ((d[off + 2] & 0xFF) << 16)
                            | ((d[off + 3] & 0xFF) << 8) | (d[off + 4] & 0xFF);
                }
                off += 5;
            } else if (type == 0x80) {
                off += 2;
            } else {
                if (off + 3 > d.length) break;
                int l = ((d[off + 1] & 0xFF) << 8) | (d[off + 2] & 0xFF);
                if (l < 3 || off + l > d.length) break;
                if ((id == 0x48 || id == 0x49) && body != null) body.write(d, off + 3, l - 3);
                off += l;
            }
        }
        return connId;
    }

    private void fetchContacts(final BluetoothDevice d) {
        if (!ensureBt()) return;
        bt.cancelDiscovery();
        toast("جارٍ الاتصال... وافق على طلب مشاركة جهات الاتصال في الهاتف الآخر");
        new Thread(() -> {
            BluetoothSocket socket = null;
            try {
                socket = d.createRfcommSocketToServiceRecord(PBAP_UUID);
                socket.connect();
                DataInputStream in = new DataInputStream(socket.getInputStream());
                OutputStream out = socket.getOutputStream();

                // 1) OBEX CONNECT
                ByteArrayOutputStream cb = new ByteArrayOutputStream();
                cb.write(0x10); cb.write(0x00); cb.write(0x20); cb.write(0x00);
                cb.write(0x46); cb.write(0x00); cb.write(0x13);
                cb.write(PBAP_TARGET);
                out.write(packet(0x80, cb.toByteArray()));
                out.flush();

                int[] op = new int[1];
                byte[] resp = readObex(in, op);
                if (op[0] != 0xA0) {
                    throw new IOException("رفض الهاتف الاتصال (0x" + Integer.toHexString(op[0]) + ")");
                }
                long connId = parseHeaders(resp, 4, null);
                byte[] connHdr = connId >= 0
                        ? new byte[]{(byte) 0xCB, (byte) (connId >> 24), (byte) (connId >> 16),
                                (byte) (connId >> 8), (byte) connId}
                        : new byte[0];

                // 2) GET telecom/pb.vcf
                ByteArrayOutputStream g = new ByteArrayOutputStream();
                g.write(connHdr);
                byte[] type = "x-bt/phonebook\0".getBytes(StandardCharsets.US_ASCII);
                g.write(0x42); g.write((type.length + 3) >> 8); g.write(type.length + 3);
                g.write(type);
                byte[] name = "telecom/pb.vcf\0".getBytes(StandardCharsets.UTF_16BE);
                g.write(0x01); g.write((name.length + 3) >> 8); g.write(name.length + 3);
                g.write(name);
                byte[] ap = {0x06, 0x08, 0, 0, 0, 0, 0, 0, 0x01, (byte) 0x87,
                        0x07, 0x01, 0x01,
                        0x04, 0x02, (byte) 0xFF, (byte) 0xFF,
                        0x05, 0x02, 0x00, 0x00};
                g.write(0x4C); g.write((ap.length + 3) >> 8); g.write(ap.length + 3);
                g.write(ap);
                out.write(packet(0x83, g.toByteArray()));
                out.flush();

                ByteArrayOutputStream vcf = new ByteArrayOutputStream();
                while (true) {
                    byte[] data = readObex(in, op);
                    parseHeaders(data, 0, vcf);
                    if (op[0] == 0x90) {
                        out.write(packet(0x83, connHdr));
                        out.flush();
                    } else if (op[0] == 0xA0) {
                        break;
                    } else {
                        throw new IOException("رفض الهاتف الطلب (0x" + Integer.toHexString(op[0]) + ")");
                    }
                }

                try {
                    out.write(packet(0x81, connHdr));
                    out.flush();
                } catch (Exception ignored) { }

                final ArrayList<Contact> found =
                        parseVcf(new String(vcf.toByteArray(), StandardCharsets.UTF_8));
                runOnUiThread(() -> {
                    contacts.clear();
                    contactLabels.clear();
                    for (Contact c : found) {
                        contacts.add(c);
                        contactLabels.add(label(c));
                    }
                    contactAdapter.notifyDataSetChanged();
                    toast(found.isEmpty()
                            ? "لم تصل أي جهات اتصال"
                            : "وصلت " + found.size() + " جهة اتصال");
                });
            } catch (Exception e) {
                uiToast("تعذر جلب الجهات: " + e.getMessage()
                        + "\nتأكد أن الهاتف الآخر سمح بمشاركة جهات الاتصال");
            } finally {
                try { if (socket != null) socket.close(); } catch (IOException ignored) { }
            }
        }).start();
    }

    // --------------------------------------------------- فتح ملف VCF

    private void handleIntent(Intent intent) {
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction())
                && intent.getData() != null) {
            loadUri(intent.getData());
            setIntent(new Intent());
        }
    }

    private void pickFiles() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, 10);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != 10 || resultCode != RESULT_OK || data == null) return;
        ClipData clip = data.getClipData();
        if (clip != null) {
            for (int k = 0; k < clip.getItemCount(); k++) loadUri(clip.getItemAt(k).getUri());
        } else if (data.getData() != null) {
            loadUri(data.getData());
        }
    }

    private void loadUri(Uri uri) {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) bo.write(buf, 0, n);
            ArrayList<Contact> found =
                    parseVcf(new String(bo.toByteArray(), StandardCharsets.UTF_8));
            for (Contact c : found) {
                contacts.add(c);
                contactLabels.add(label(c));
            }
            contactAdapter.notifyDataSetChanged();
            toast("تمت إضافة " + found.size() + " جهة اتصال");
        } catch (Exception e) {
            toast("تعذرت قراءة الملف: " + e.getMessage());
        }
    }

    private String label(Contact c) {
        StringBuilder sb = new StringBuilder(c.name);
        if (!c.phones.isEmpty()) sb.append("\n").append(String.join(", ", c.phones));
        if (!c.emails.isEmpty()) sb.append("\n").append(String.join(", ", c.emails));
        return sb.toString();
    }

    private ArrayList<Contact> parseVcf(String text) {
        ArrayList<Contact> out = new ArrayList<>();
        text = text.replace("\r\n", "\n").replace("\r", "\n")
                .replace("\n ", "").replace("\n\t", "");
        String[] lines = text.split("\n");
        Contact cur = null;
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].trim();
            if (l.equalsIgnoreCase("BEGIN:VCARD")) { cur = new Contact(); continue; }
            if (l.equalsIgnoreCase("END:VCARD")) {
                if (cur != null) {
                    if (cur.name.isEmpty()) cur.name = cur.nameFromN;
                    if (cur.name.isEmpty() && !cur.phones.isEmpty()) cur.name = cur.phones.get(0);
                    if (cur.name.isEmpty()) cur.name = "(بدون اسم)";
                    out.add(cur);
                }
                cur = null;
                continue;
            }
            if (cur == null) continue;

            boolean qp = l.toUpperCase().contains("QUOTED-PRINTABLE");
            while (qp && l.endsWith("=") && i + 1 < lines.length) {
                l = l.substring(0, l.length() - 1) + lines[++i].trim();
            }
            int colon = l.indexOf(':');
            if (colon < 0) continue;
            String key = l.substring(0, colon).toUpperCase();
            String val = l.substring(colon + 1).trim();
            if (qp) val = decodeQp(val);

            int semi = key.indexOf(';');
            String prop = semi >= 0 ? key.substring(0, semi) : key;
            int dot = prop.lastIndexOf('.');
            if (dot >= 0) prop = prop.substring(dot + 1);

            if (prop.equals("FN")) {
                cur.name = val;
            } else if (prop.equals("N")) {
                String[] p = val.split(";", -1);
                String last = p.length > 0 ? p[0] : "";
                String first = p.length > 1 ? p[1] : "";
                cur.nameFromN = (first + " " + last).trim();
            } else if (prop.equals("TEL")) {
                if (!val.isEmpty()) cur.phones.add(val);
            } else if (prop.equals("EMAIL")) {
                if (!val.isEmpty()) cur.emails.add(val);
            }
        }
        return out;
    }

    private String decodeQp(String s) {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '=' && i + 2 < s.length() && isHex(s.charAt(i + 1)) && isHex(s.charAt(i + 2))) {
                bo.write(Integer.parseInt(s.substring(i + 1, i + 3), 16));
                i += 2;
            } else {
                byte[] b = String.valueOf(ch).getBytes(StandardCharsets.UTF_8);
                bo.write(b, 0, b.length);
            }
        }
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }

    private boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'A' && c <= 'F') || (c >= 'a' && c <= 'f');
    }

    // ------------------------------------------------------------ الحفظ

    private void selectAll() {
        for (int i = 0; i < contacts.size(); i++) contactList.setItemChecked(i, true);
    }

    private void saveSelected() {
        if (checkSelfPermission(Manifest.permission.WRITE_CONTACTS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_CONTACTS}, 2);
            toast("اضغط سماح، ثم اضغط حفظ مرة أخرى");
            return;
        }
        SparseBooleanArray sel = contactList.getCheckedItemPositions();
        int saved = 0, failed = 0;
        for (int i = 0; i < contacts.size(); i++) {
            if (sel.get(i)) {
                if (saveContact(contacts.get(i))) saved++; else failed++;
            }
        }
        if (saved == 0 && failed == 0) {
            toast("حدد جهة اتصال واحدة على الأقل أولًا");
        } else {
            toast("تم الحفظ: " + saved + (failed > 0 ? "، فشل: " + failed : ""));
            contactList.clearChoices();
            contactAdapter.notifyDataSetChanged();
        }
    }

    private boolean saveContact(Contact c) {
        try {
            ArrayList<ContentProviderOperation> ops = new ArrayList<>();
            ops.add(ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                    .build());
            ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE,
                            ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, c.name)
                    .build());
            for (String p : c.phones) {
                ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE,
                                ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, p)
                        .withValue(ContactsContract.CommonDataKinds.Phone.TYPE,
                                ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                        .build());
            }
            for (String e : c.emails) {
                ops.add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                        .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                        .withValue(ContactsContract.Data.MIMETYPE,
                                ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE)
                        .withValue(ContactsContract.CommonDataKinds.Email.ADDRESS, e)
                        .withValue(ContactsContract.CommonDataKinds.Email.TYPE,
                                ContactsContract.CommonDataKinds.Email.TYPE_HOME)
                        .build());
            }
            getContentResolver().applyBatch(ContactsContract.AUTHORITY, ops);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
