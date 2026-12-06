package com.ges.gamm.freeze;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;

final class FreezeJournal extends SQLiteOpenHelper {
    static final String FREEZING = "FREEZING";
    static final String FROZEN = "FROZEN";
    static final String RESTORING = "RESTORING";
    static final String PENDING = "PENDING";
    static final String APPLIED = "APPLIED";
    static final String FAILED = "FAILED";
    static final String CONFLICT = "CONFLICT";
    static final String INTERRUPTED = "INTERRUPTED";

    record Entry(String id, String label, int user, String identity,
                 int original, String phase, long event) {}

    FreezeJournal(Context context) { super(context, "gamm-operations.db", null, 1); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE events (_id INTEGER PRIMARY KEY, ts INTEGER NOT NULL,"
                + " batch TEXT NOT NULL, package TEXT NOT NULL, label TEXT NOT NULL, android_user INTEGER NOT NULL,"
                + " action TEXT NOT NULL, status TEXT NOT NULL, original INTEGER NOT NULL,"
                + " target INTEGER NOT NULL, detail TEXT NOT NULL, updated INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE active (package TEXT NOT NULL, android_user INTEGER NOT NULL,"
                + " label TEXT NOT NULL, identity TEXT NOT NULL, original INTEGER NOT NULL,"
                + " phase TEXT NOT NULL, event INTEGER NOT NULL, PRIMARY KEY (package, android_user))");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Unsupported journal schema " + newVersion);
    }

    List<Entry> active(int user) {
        List<Entry> rows = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("active",
                new String[] {"package", "label", "android_user", "identity", "original", "phase", "event"},
                "android_user=?", new String[] {Integer.toString(user)}, null, null, "label COLLATE NOCASE")) {
            while (cursor.moveToNext()) {
                rows.add(new Entry(cursor.getString(0), cursor.getString(1), cursor.getInt(2),
                        cursor.getString(3), cursor.getInt(4), cursor.getString(5), cursor.getLong(6)));
            }
        }
        return rows;
    }

    Entry prepare(String batch, Entry target, boolean restoring) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            int from = restoring ? FreezePolicy.DISABLED : target.original();
            int to = restoring ? target.original() : FreezePolicy.DISABLED;
            long event = addEvent(db, batch, target, restoring ? "RESTORE" : "FREEZE",
                    PENDING, from, to, "");
            String phase = restoring ? RESTORING : FREEZING;
            ContentValues values = new ContentValues();
            values.put("phase", phase);
            values.put("event", event);
            if (restoring) {
                if (db.update("active", values, "package=? AND android_user=? AND phase='FROZEN'",
                        key(target)) != 1) throw new IllegalStateException("No restorable record");
            } else {
                values.put("package", target.id());
                values.put("android_user", target.user());
                values.put("label", target.label());
                values.put("identity", target.identity());
                values.put("original", target.original());
                db.insertOrThrow("active", null, values);
            }
            db.setTransactionSuccessful();
            return new Entry(target.id(), target.label(), target.user(), target.identity(),
                    target.original(), phase, event);
        } finally {
            db.endTransaction();
        }
    }

    long startedAt(long event) {
        try (Cursor cursor = getReadableDatabase().query("events", new String[] {"ts"}, "_id=?",
                new String[] {Long.toString(event)}, null, null, null)) {
            return cursor.moveToFirst() ? cursor.getLong(0) : 0;
        }
    }

    void reject(String batch, Entry target, boolean restoring, String detail) {
        addEvent(getWritableDatabase(), batch, target, restoring ? "RESTORE" : "FREEZE",
                FAILED, restoring ? FreezePolicy.DISABLED : target.original(),
                restoring ? target.original() : FreezePolicy.DISABLED, detail);
    }

    void finish(Entry entry, String status, boolean keepFrozen, String detail) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues changes = new ContentValues();
            changes.put("status", status);
            changes.put("detail", detail);
            changes.put("updated", System.currentTimeMillis());
            db.update("events", changes, "_id=?", new String[] {Long.toString(entry.event())});
            if (keepFrozen) {
                ContentValues active = new ContentValues();
                active.put("phase", FROZEN);
                db.update("active", active, "package=? AND android_user=?", key(entry));
            } else {
                db.delete("active", "package=? AND android_user=?", key(entry));
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    void externalChange(Entry entry, String detail) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            addEvent(db, "reconcile", entry, "RECONCILE", CONFLICT, FreezePolicy.DISABLED, -1, detail);
            db.delete("active", "package=? AND android_user=?", key(entry));
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private long addEvent(SQLiteDatabase db, String batch, Entry entry, String action,
                          String status, int from, int to, String detail) {
        long now = System.currentTimeMillis();
        ContentValues values = new ContentValues();
        values.put("ts", now);
        values.put("updated", now);
        values.put("batch", batch);
        values.put("package", entry.id());
        values.put("label", entry.label());
        values.put("android_user", entry.user());
        values.put("action", action);
        values.put("status", status);
        values.put("original", from);
        values.put("target", to);
        values.put("detail", detail);
        return db.insertOrThrow("events", null, values);
    }

    private static String[] key(Entry entry) {
        return new String[] {entry.id(), Integer.toString(entry.user())};
    }

    List<FreezeRepository.Event> history() {
        List<FreezeRepository.Event> rows = new ArrayList<>();
        try (Cursor c = events("150")) {
            while (c.moveToNext()) {
                rows.add(new FreezeRepository.Event(c.getLong(0), c.getString(1), c.getString(2),
                        c.getString(3), c.getString(5), c.getString(6), c.getInt(7),
                        c.getInt(8), c.getString(9)));
            }
        }
        return rows;
    }

    void export(Writer writer) throws IOException {
        writer.write("timestamp_ms,batch,package,label,android_user,action,status,previous_state,target_state,detail,updated_ms\r\n");
        try (Cursor c = events(null)) {
            while (c.moveToNext()) {
                for (int i = 0; i < c.getColumnCount(); i++) {
                    if (i > 0) writer.write(',');
                    String value = c.getString(i);
                    if (c.getType(i) == Cursor.FIELD_TYPE_STRING) {
                        String trimmed = value.trim();
                        if (!trimmed.isEmpty() && "=+-@".indexOf(trimmed.charAt(0)) >= 0) value = "'" + value;
                        writer.write('"');
                        writer.write(value.replace("\"", "\"\""));
                        writer.write('"');
                    } else writer.write(value);
                }
                writer.write("\r\n");
            }
        }
    }

    private Cursor events(String limit) {
        return getReadableDatabase().query("events", new String[] {"ts", "batch", "package", "label",
                "android_user", "action", "status", "original", "target", "detail", "updated"}, null,
                null, null, null, "_id DESC", limit);
    }
}
