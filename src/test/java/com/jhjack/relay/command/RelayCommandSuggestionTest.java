package com.jhjack.relay.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code /relay remove} 等指令 Tab 自动补全过滤单测（对应 Issue #1）。
 */
class RelayCommandSuggestionTest {

    private static List<String> suggestText(Iterable<String> candidates, String input) throws Exception {
        Suggestions result = RelayCommand.suggestNames(
                candidates, new SuggestionsBuilder(input, 0)).get();
        return result.getList().stream().map(Suggestion::getText).toList();
    }

    @Test
    void filtersPlayerNamesByTypedPrefixLikeVanillaKick() throws Exception {
        List<String> players = List.of("alice", "bread", "frog", "zeta");

        assertEquals(List.of("alice", "bread", "frog", "zeta"), suggestText(players, ""));
        assertEquals(List.of("bread"), suggestText(players, "b"));
        assertEquals(List.of("bread"), suggestText(players, "B"));
        assertEquals(List.of("zeta"), suggestText(players, "ze"));
        assertTrue(suggestText(players, "missing").isEmpty());
    }

    @Test
    void dispatcherIntegratesPrefixFilteringForRemoveCommand() throws Exception {
        List<String> queued = List.of("alice", "bread", "frog", "zeta");
        CommandDispatcher<Object> dispatcher = new CommandDispatcher<>();
        dispatcher.register(LiteralArgumentBuilder.literal("relay")
                .then(LiteralArgumentBuilder.literal("remove")
                        .then(RequiredArgumentBuilder.argument("name", StringArgumentType.word())
                                .suggests((ctx, builder) -> RelayCommand.suggestNames(queued, builder)))));

        Suggestions s1 = dispatcher.getCompletionSuggestions(
                dispatcher.parse("relay remove b", new Object())).get();
        assertEquals(List.of("bread"), s1.getList().stream().map(Suggestion::getText).toList());

        Suggestions s2 = dispatcher.getCompletionSuggestions(
                dispatcher.parse("relay remove ", new Object())).get();
        assertEquals(List.of("alice", "bread", "frog", "zeta"),
                s2.getList().stream().map(Suggestion::getText).toList());
    }

    @Test
    void supportsVanillaSubwordMatchingForTeamNames() throws Exception {
        List<String> teams = List.of("bingo_red", "bingo_pink", "red", "pink", "gray");
        assertEquals(List.of("bingo_pink", "pink"), suggestText(teams, "pin"));
        assertEquals(List.of("gray"), suggestText(teams, "g"));
    }
}
