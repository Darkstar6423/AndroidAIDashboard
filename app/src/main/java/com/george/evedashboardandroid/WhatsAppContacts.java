package com.george.evedashboardandroid;

import android.Manifest;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.Data;

import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The people WhatsApp can call, for the "video call" and "voice call" commands.
 *
 * WhatsApp adds a "video call" and a "voice call" entry to each contact in the tablet's address
 * book that uses WhatsApp. Opening such an entry starts the call; that is what the Contacts app
 * does too. It needs permission to read contacts, and WhatsApp insists on the phone permission.
 *
 * On some tablets WhatsApp adds none (seen with no WhatsApp account registered in Android).
 * Then EVE looks up the phone number, opens the person's chat with a WhatsApp link, and
 * {@link WhatsAppCaller} presses the call button there.
 */
final class WhatsAppContacts {

    static final String[] PERMISSIONS = {Manifest.permission.READ_CONTACTS,
            Manifest.permission.CALL_PHONE};

    private static final String VIDEO_CALL = "vnd.android.cursor.item/vnd.com.whatsapp.video.call";
    private static final String VOICE_CALL = "vnd.android.cursor.item/vnd.com.whatsapp.voip.call";

    /** One person, with the address book entry that calls them or, from {@link #loadPhones}, their number. */
    static final class Entry {
        final long contactId;
        final long dataId;
        final String name;
        /** International, like +15551234567. Null for WhatsApp's own entries. */
        @Nullable final String number;

        Entry(long contactId, long dataId, String name) {
            this(contactId, dataId, name, null);
        }

        Entry(long contactId, long dataId, String name, @Nullable String number) {
            this.contactId = contactId;
            this.dataId = dataId;
            this.name = name;
            this.number = number;
        }
    }

    private WhatsAppContacts() {}

    static boolean isAllowed(Context context) {
        for (String permission : PERMISSIONS) {
            if (ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }

    /** Everyone WhatsApp added a call entry for. Call off the main thread. */
    static List<Entry> load(Context context, boolean video) {
        List<Entry> entries = new ArrayList<>();
        // A contact's preferred number first, as find() keeps one entry per contact.
        try (Cursor c = context.getContentResolver().query(Data.CONTENT_URI,
                new String[] {Data.CONTACT_ID, Data._ID, Data.DISPLAY_NAME},
                Data.MIMETYPE + "=?", new String[] {mimeType(video)},
                Data.IS_SUPER_PRIMARY + " DESC, " + Data._ID)) {
            while (c != null && c.moveToNext()) {
                if (!c.isNull(2)) entries.add(new Entry(c.getLong(0), c.getLong(1), c.getString(2)));
            }
        }
        return entries;
    }

    /**
     * Everyone in the address book with an international phone number, each contact's preferred
     * number first, then mobiles. Call off the main thread.
     */
    static List<Entry> loadPhones(Context context) {
        List<Entry> entries = new ArrayList<>();
        try (Cursor c = context.getContentResolver().query(Phone.CONTENT_URI,
                new String[] {Phone.CONTACT_ID, Phone._ID, Phone.DISPLAY_NAME, Phone.NORMALIZED_NUMBER},
                null, null,
                Phone.IS_SUPER_PRIMARY + " DESC, " + Phone.TYPE + "=" + Phone.TYPE_MOBILE + " DESC, " + Phone._ID)) {
            while (c != null && c.moveToNext()) {
                String number = c.getString(3);
                if (c.isNull(2) || number == null || !number.startsWith("+")) continue;
                entries.add(new Entry(c.getLong(0), c.getLong(1), c.getString(2), number));
            }
        }
        return entries;
    }

    private static String mimeType(boolean video) {
        return video ? VIDEO_CALL : VOICE_CALL;
    }

    /** Opens the chat with a person from {@link #loadPhones}. */
    static Intent chatIntent(Entry person) {
        return new Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + person.number.replaceAll("\\D", "")))
                .setPackage(WhatsAppCaller.WHATSAPP)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    /** Starts a call with a person from {@link #load}. */
    static Intent callIntent(Entry entry, boolean video) {
        return new Intent(Intent.ACTION_VIEW)
                .setDataAndType(ContentUris.withAppendedId(Data.CONTENT_URI, entry.dataId),
                        mimeType(video))
                .setPackage(WhatsAppCaller.WHATSAPP)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    /**
     * The people a spoken name could mean, one entry each: those with exactly that name, or else
     * those whose name contains all the spoken words ("John" = John Smith). More than one means
     * the name isn't clear enough to call anyone.
     *
     * {@code names} are the recognizer's guesses, best first. The first guess that fits anyone
     * decides, so an unlikely guess can't call the wrong person.
     */
    static List<Entry> find(List<Entry> entries, List<String> names) {
        for (String name : names) {
            String said = AppMatcher.words(name).replaceFirst("^(to|with) ", "").replaceFirst("^my ", "");
            if (said.isEmpty()) continue;
            Map<Long, Entry> exact = new LinkedHashMap<>();
            Map<Long, Entry> partial = new LinkedHashMap<>();
            for (Entry entry : entries) {
                String full = AppMatcher.words(entry.name);
                if (full.replace(" ", "").equals(said.replace(" ", ""))) {
                    exact.putIfAbsent(entry.contactId, entry);
                } else if (Arrays.asList(full.split(" ")).containsAll(Arrays.asList(said.split(" ")))) {
                    partial.putIfAbsent(entry.contactId, entry);
                }
            }
            if (!exact.isEmpty()) return withoutSameNumber(exact.values());
            if (!partial.isEmpty()) return withoutSameNumber(partial.values());
        }
        return new ArrayList<>();
    }

    /** The same person saved twice (say, in two address books) isn't two people to choose from. */
    private static List<Entry> withoutSameNumber(Iterable<Entry> entries) {
        List<Entry> result = new ArrayList<>();
        Set<String> numbers = new HashSet<>();
        for (Entry entry : entries) {
            if (entry.number == null || numbers.add(entry.number)) result.add(entry);
        }
        return result;
    }
}
