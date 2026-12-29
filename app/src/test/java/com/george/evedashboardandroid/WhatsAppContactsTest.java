package com.george.evedashboardandroid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Calls go to the person who was named, and to nobody when it isn't clear who that is. */
public class WhatsAppContactsTest {

    private static final List<WhatsAppContacts.Entry> PEOPLE = Arrays.asList(
            new WhatsAppContacts.Entry(1, 10, "Mum"),
            new WhatsAppContacts.Entry(2, 20, "John Smith"),
            new WhatsAppContacts.Entry(2, 21, "John Smith"), // a second number
            new WhatsAppContacts.Entry(3, 30, "John Doe"),
            new WhatsAppContacts.Entry(4, 40, "Zo\u00eb O'Neil"),
            new WhatsAppContacts.Entry(5, 50, "Anna Maria Jones"),
            new WhatsAppContacts.Entry(6, 60, "Anna"),
            new WhatsAppContacts.Entry(7, 70, "Hannah"));

    private static List<Long> find(String... names) {
        List<Long> ids = new ArrayList<>();
        for (WhatsAppContacts.Entry e : WhatsAppContacts.find(PEOPLE, Arrays.asList(names))) ids.add(e.dataId);
        return ids;
    }

    @Test
    public void onePerson() {
        assertEquals(Arrays.asList(10L), find("mum."));
        assertEquals(Arrays.asList(10L), find("my mum"));
        assertEquals(Arrays.asList(20L), find("John Smith"));
        assertEquals(Arrays.asList(20L), find("smith"));
        assertEquals(Arrays.asList(40L), find("zoe oneil"));
        assertEquals(Arrays.asList(50L), find("Anna Jones"));
        assertEquals(Arrays.asList(60L), find("Anna")); // the exact name wins
    }

    @Test
    public void unclearOrUnknown() {
        assertEquals(Arrays.asList(20L, 30L), find("John"));
        assertEquals(new ArrayList<Long>(), find("Jo"));
        assertEquals(new ArrayList<Long>(), find("John Jones"));
    }

    @Test
    public void samePersonSavedTwice() {
        List<WhatsAppContacts.Entry> saved = Arrays.asList(
                new WhatsAppContacts.Entry(1, 10, "Sam", "+15550100001"),
                new WhatsAppContacts.Entry(2, 20, "Sam", "+15550100001"));
        assertEquals(1, WhatsAppContacts.find(saved, Arrays.asList("Sam")).size());
    }

    @Test
    public void onlyTheRightChatIsCalled() {
        assertTrue(WhatsAppCaller.isPerson("John Smith", "John Smith", "+15550100001"));
        assertTrue(WhatsAppCaller.isPerson("+1 (555) 010-0001", "John Smith", "+15550100001"));
        assertFalse(WhatsAppCaller.isPerson("John", "John Smith", "+15550100001"));
        assertFalse(WhatsAppCaller.isPerson("John Smith Work", "John Smith", "+15550100001"));
        assertFalse(WhatsAppCaller.isPerson("", "John Smith", "+15550100001"));
    }

    @Test
    public void callButtons() {
        assertTrue(WhatsAppCaller.isCallLabel("Video call", true));
        assertFalse(WhatsAppCaller.isCallLabel("Video call", false));
        assertTrue(WhatsAppCaller.isCallLabel("Voice call", false));
        assertFalse(WhatsAppCaller.isCallLabel("Missed video call", true));
        assertTrue(WhatsAppCaller.isGeneralCallLabel("Call"));
        assertFalse(WhatsAppCaller.isGeneralCallLabel("Cancel"));
    }

    @Test
    public void bestGuessDecides() {
        assertEquals(Arrays.asList(50L), find("Maria", "Hannah"));
        assertEquals(Arrays.asList(70L), find("Hanover", "Hannah"));
    }
}
