package com.galaxyrio.gracelauncher.assistant;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.provider.OpenableColumns;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

// Java-only: this separate process may not load the test APK's Kotlin runtime.
// Manifest readPermission is deliberately not requested: Android skips URI grants for public providers.
public final class AttachmentUriTestProvider extends ContentProvider {
    public static final String AUTHORITY = "com.galaxyrio.test.attachmentprovider";
    public static final String DELAY_PARAMETER = "delayMs";
    public static final String PROCESS_MARKER_SUFFIX = ".provider-pid";

    private static final String TARGET_PACKAGE = "com.galaxyrio.gracelauncher";
    private static final long MAX_DELAY_MILLIS = 1_500L;
    private static final String CREATE_FIXTURE_METHOD = "createFixture";
    private static final String GRANT_READ_METHOD = "grantRead";
    private static final String REVOKE_READ_METHOD = "revokeRead";
    private static final String DELETE_FIXTURE_METHOD = "deleteFixture";
    private static final String PROVIDER_PID_METHOD = "providerPid";
    private static final String TRACE_METHOD = "trace";
    private final Map<String, int[]> traces = new HashMap<>();
    private static final String FIXTURE_BYTES_KEY = "fixtureBytes";
    private static final String FIXTURE_CREATED_KEY = "fixtureCreated";
    private static final String FIXTURE_URI_KEY = "fixtureUri";
    private static final String FIXTURE_PERMISSION_UPDATED_KEY = "fixturePermissionUpdated";
    private static final String PROVIDER_PID_KEY = "providerPid";
    private static final String TYPE_PARAMETER = "type";
    private static final String NAME_PARAMETER = "name";
    private static final Pattern ID_PATTERN = Pattern.compile("attachment-[0-9a-fA-F-]{36}");
    private static final Set<String> QUERY_PARAMETERS = new HashSet<>(Arrays.asList(
            TYPE_PARAMETER, NAME_PARAMETER, DELAY_PARAMETER));

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        enforceFixtureCaller();
        if (arg == null) throw new IllegalArgumentException("fixture id is required");

        switch (method) {
            case CREATE_FIXTURE_METHOD: {
                byte[] bytes = extras == null ? null : extras.getByteArray(FIXTURE_BYTES_KEY);
                if (bytes == null) throw new IllegalArgumentException("fixture bytes are required");
                writeBytes(fixtureFile(arg), bytes);
                Bundle result = new Bundle();
                result.putBoolean(FIXTURE_CREATED_KEY, true);
                return result;
            }
            case GRANT_READ_METHOD: {
                Uri uri = fixtureUri(arg, extras == null ? null : extras.getString(FIXTURE_URI_KEY));
                if (!fixtureFile(arg).isFile()) throw new IllegalStateException("fixture does not exist");
                long identity = Binder.clearCallingIdentity();
                try {
                    providerContext().grantUriPermission(
                            TARGET_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } finally {
                    Binder.restoreCallingIdentity(identity);
                }
                Bundle result = new Bundle();
                result.putBoolean(FIXTURE_PERMISSION_UPDATED_KEY, true);
                return result;
            }
            case REVOKE_READ_METHOD: {
                Uri uri = fixtureUri(arg, extras == null ? null : extras.getString(FIXTURE_URI_KEY));
                long identity = Binder.clearCallingIdentity();
                try {
                    providerContext().revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } finally {
                    Binder.restoreCallingIdentity(identity);
                }
                Bundle result = new Bundle();
                result.putBoolean(FIXTURE_PERMISSION_UPDATED_KEY, true);
                return result;
            }
            case PROVIDER_PID_METHOD: {
                Bundle result = new Bundle();
                File marker = fixtureFile(arg, PROCESS_MARKER_SUFFIX);
                if (marker.isFile()) {
                    try {
                        result.putInt(PROVIDER_PID_KEY, Integer.parseInt(readText(marker)));
                    } catch (NumberFormatException ignored) {
                        // An incomplete marker is equivalent to no provider PID.
                    }
                }
                return result;
            }
            case TRACE_METHOD: {
                fixtureFile(arg);
                Bundle result = new Bundle();
                synchronized (traces) {
                    result.putString("trace", Arrays.toString(traces.get(arg)));
                }
                return result;
            }
            case DELETE_FIXTURE_METHOD:
                fixtureFile(arg).delete();
                fixtureFile(arg, PROCESS_MARKER_SUFFIX).delete();
                synchronized (traces) { traces.remove(arg); }
                return new Bundle();
            default:
                throw new IllegalStateException("unsupported attachment test provider call: " + method);
        }
    }

    @Override
    public String getType(Uri uri) {
        traceRead(uri, 0);
        requireReadGrant(uri);
        fixtureId(uri);
        return uri.getQueryParameter(TYPE_PARAMETER);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                         String[] selectionArgs, String sortOrder) {
        traceRead(uri, 1);
        requireReadGrant(uri);
        fixtureId(uri);
        String[] columns = projection == null
                ? new String[]{OpenableColumns.DISPLAY_NAME}
                : projection;
        MatrixCursor cursor = new MatrixCursor(columns);
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(columns[i])) {
                row[i] = uri.getQueryParameter(NAME_PARAMETER);
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        traceRead(uri, 2);
        requireReadGrant(uri);
        if (!"r".equals(mode)) throw new IllegalArgumentException("read-only test provider");
        String id = fixtureId(uri);
        File source = fixtureFile(id);
        long delay = parseLongOrDefault(uri.getQueryParameter(DELAY_PARAMETER), 0L);
        if (delay < 0L || delay > MAX_DELAY_MILLIS) {
            throw new IllegalArgumentException("invalid provider delay");
        }
        if (delay > 0L) {
            writeText(fixtureFile(id, PROCESS_MARKER_SUFFIX), Integer.toString(Process.myPid()));
            try {
                Thread.sleep(delay);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(failure);
            }
        }
        return ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new IllegalStateException("read-only test provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new IllegalStateException("read-only test provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new IllegalStateException("read-only test provider");
    }

    public static void createFixture(Context context, String id, byte[] bytes) {
        Bundle extras = new Bundle();
        extras.putByteArray(FIXTURE_BYTES_KEY, bytes);
        Bundle result = context.getContentResolver().call(callUri(), CREATE_FIXTURE_METHOD, id, extras);
        if (result == null || !result.getBoolean(FIXTURE_CREATED_KEY)) {
            throw new IllegalStateException("fixture was not created");
        }
    }

    public static void grantReadPermission(Context context, Uri uri) {
        String id = fixtureId(uri);
        Bundle extras = new Bundle();
        extras.putString(FIXTURE_URI_KEY, uri.toString());
        Bundle result = context.getContentResolver().call(callUri(), GRANT_READ_METHOD, id, extras);
        if (result == null || !result.getBoolean(FIXTURE_PERMISSION_UPDATED_KEY)) {
            throw new IllegalStateException("fixture permission was not updated");
        }
    }

    public static void revokeReadPermission(Context context, Uri uri) {
        String id = fixtureId(uri);
        Bundle extras = new Bundle();
        extras.putString(FIXTURE_URI_KEY, uri.toString());
        Bundle result = context.getContentResolver().call(callUri(), REVOKE_READ_METHOD, id, extras);
        if (result == null || !result.getBoolean(FIXTURE_PERMISSION_UPDATED_KEY)) {
            throw new IllegalStateException("fixture permission was not updated");
        }
    }

    public static Integer providerPid(Context context, String id) {
        Bundle result = context.getContentResolver().call(callUri(), PROVIDER_PID_METHOD, id, null);
        return result == null || !result.containsKey(PROVIDER_PID_KEY)
                ? null
                : result.getInt(PROVIDER_PID_KEY);
    }

    // Synthetic fixture only: counts type/query/open attempts and the last caller UID/PID, never content/URIs.
    public static String trace(Context context, String id) {
        Bundle result = context.getContentResolver().call(callUri(), TRACE_METHOD, id, null);
        return result == null ? "missing" : result.getString("trace");
    }

    private void traceRead(Uri uri, int operation) {
        String id = fixtureId(uri);
        synchronized (traces) {
            int[] trace = traces.get(id);
            if (trace == null) { trace = new int[5]; traces.put(id, trace); }
            trace[operation]++;
            trace[3] = Binder.getCallingUid();
            trace[4] = Binder.getCallingPid();
        }
    }

    public static void deleteFixture(Context context, String id) {
        context.getContentResolver().call(callUri(), DELETE_FIXTURE_METHOD, id, null);
    }

    private static Uri callUri() {
        return new Uri.Builder().scheme("content").authority(AUTHORITY).build();
    }

    private static Uri fixtureUri(String id, String rawUri) {
        if (rawUri == null) throw new IllegalArgumentException("fixture URI is required");
        Uri uri = Uri.parse(rawUri);
        if (!fixtureId(uri).equals(id)) throw new IllegalArgumentException("fixture URI id does not match");
        return uri;
    }

    private static String fixtureId(Uri uri) {
        if (!"content".equals(uri.getScheme())
                || !AUTHORITY.equals(uri.getAuthority())
                || uri.getPathSegments().size() != 1
                || uri.getFragment() != null
                || !QUERY_PARAMETERS.containsAll(uri.getQueryParameterNames())) {
            throw new IllegalArgumentException("invalid attachment fixture URI");
        }
        String id = uri.getPathSegments().get(0);
        if (!ID_PATTERN.matcher(id).matches()) {
            throw new IllegalArgumentException("invalid attachment fixture id");
        }
        return id;
    }

    private File fixtureFile(String id) {
        return fixtureFile(id, "");
    }

    private File fixtureFile(String id, String suffix) {
        if (id == null || !ID_PATTERN.matcher(id).matches()) {
            throw new IllegalArgumentException("invalid attachment fixture id");
        }
        File cache = providerContext().getCacheDir();
        if (!cache.isDirectory() && !cache.mkdirs() && !cache.isDirectory()) {
            throw new IllegalStateException("unable to create fixture cache directory");
        }
        return new File(cache, id + suffix);
    }

    private void enforceFixtureCaller() {
        Context providerContext = providerContext();
        PackageManager packageManager = providerContext.getPackageManager();
        final int targetUid;
        try {
            targetUid = packageManager.getApplicationInfo(TARGET_PACKAGE, 0).uid;
        } catch (PackageManager.NameNotFoundException failure) {
            throw new SecurityException("Unauthorized attachment fixture caller", failure);
        }
        if (Binder.getCallingUid() != targetUid
                || packageManager.checkSignatures(providerContext.getPackageName(), TARGET_PACKAGE)
                != PackageManager.SIGNATURE_MATCH) {
            throw new SecurityException("Unauthorized attachment fixture caller");
        }
    }

    private void requireReadGrant(Uri uri) {
        if (Binder.getCallingUid() != Process.myUid()
                && providerContext().checkCallingUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                != PackageManager.PERMISSION_GRANTED) {
            throw new SecurityException("Attachment fixture read requires a URI grant");
        }
    }

    private Context providerContext() {
        Context context = getContext();
        if (context == null) throw new IllegalStateException("provider context unavailable");
        return context;
    }

    private static long parseLongOrDefault(String value, long fallback) {
        if (value == null) return fallback;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static void writeBytes(File file, byte[] bytes) {
        try (FileOutputStream output = new FileOutputStream(file)) {
            output.write(bytes);
        } catch (IOException failure) {
            throw new IllegalStateException("unable to write attachment fixture", failure);
        }
    }

    private static void writeText(File file, String text) {
        writeBytes(file, text.getBytes(StandardCharsets.UTF_8));
    }

    private static String readText(File file) {
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[128];
            int length;
            while ((length = input.read(buffer)) != -1) output.write(buffer, 0, length);
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new IllegalStateException("unable to read attachment fixture marker", failure);
        }
    }
}
