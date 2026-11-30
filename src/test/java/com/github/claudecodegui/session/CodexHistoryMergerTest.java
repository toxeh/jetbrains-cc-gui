package com.github.claudecodegui.session;

import com.google.gson.JsonObject;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

/** Verifies history source boundaries and submission identity reconciliation. */
public class CodexHistoryMergerTest {
    @Test
    public void nativeConfirmationWinsOverTheSameOptimisticSubmission() {
        var local = this.row("local", "native", "client", null);
        var nativeRow = this.row("confirmed", "native", "client", "item");
        assertSame(nativeRow, CodexHistoryMerger.merge(List.of(nativeRow), List.of(local)).get(0));
        assertSame(nativeRow, CodexHistoryMerger.merge(List.of(local), List.of(nativeRow)).get(0));
    }

    @Test
    public void sourceReplacementKeepsOnlyUnconfirmedWorkAndPreservesRepeatedText() {
        var legacy = this.row("same", "legacy", null, null);
        var first = this.row("same", "native", "first", "one");
        var second = this.row("same", "native", "second", "two");
        var uncertain = this.row("uncertain", null, "pending", null);
        var result = CodexHistoryMerger.reconcile(List.of(first, second), List.of(legacy, uncertain));
        assertEquals(List.of(first, second, uncertain), result);
        assertEquals(List.of(legacy, uncertain), CodexHistoryMerger.reconcile(List.of(legacy), List.of(first, uncertain)));
    }

    @Test
    public void sharedHistoryMatchesTheSameNativeUserAfterItsLocalClientIdDisappearsOnDisk() {
        var live = row("IDE question", "native", "client", "item");
        var stored = row("IDE question", "native", null, "item");
        var reply = row("external", "native", null, "external");
        var pending = row("pending", null, "new-client", null);
        assertEquals(List.of(live, reply, pending),
                CodexHistoryMerger.reconcileShared(List.of(stored), List.of(live, reply, pending)));
        assertEquals(List.of(live, reply, pending),
                CodexHistoryMerger.reconcileShared(List.of(stored, reply), List.of(live, pending)));
    }

    @Test
    public void sharedRefreshRetainsTransientPlanAndCompactionBeforeNewExternalTurns() {
        var question = row("IDE", "native", null, "user");
        var marker = com.google.gson.JsonParser.parseString("""
                {"message":{"content":[{"type":"tool_use","name":"todowrite","id":"codex-plan-operation"}]}}
                """).getAsJsonObject();
        var plan = new ClaudeSession.Message(ClaudeSession.Message.Type.ASSISTANT, "", marker);
        var compact = row("", "native", null, "codex-compaction-operation:turn");
        var answer = row("local", "native", null, "answer");
        var external = row("chat", "native", null, "external");
        var loaded = List.of(question, answer, external);
        var refreshed = CodexHistoryMerger.reconcileShared(loaded, List.of(question, plan, compact, answer));
        assertEquals(List.of(question, plan, compact, answer, external), refreshed);
        assertEquals(refreshed, CodexHistoryMerger.reconcileShared(loaded, refreshed));
    }

    private ClaudeSession.Message row(String text, String source, String client, String item) {
        JsonObject raw = new JsonObject();
        raw.addProperty("uuid", text);
        if (source != null) raw.addProperty("historySource", source);
        if (client != null) raw.addProperty("clientMessageId", client);
        if (item != null) {
            raw.addProperty("codexItemId", item);
            raw.addProperty("codexThreadId", "thread");
            raw.addProperty("codexTurnId", "turn");
        }
        return new ClaudeSession.Message(ClaudeSession.Message.Type.USER, text, raw);
    }
}
