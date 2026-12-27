/*
 *     SPDX-License-Identifier: AGPL-3.0-only
 *
 *     Copyright (C) RainbowDashLabs and Contributor
 */
package de.chojo.repbot.dao.access.guild.reputation.sub.ranking;

import de.chojo.repbot.dao.access.guild.reputation.sub.Rankings;
import de.chojo.repbot.dao.access.guild.settings.sub.ReputationMode;
import de.chojo.repbot.dao.snapshots.RankingEntry;
import de.chojo.repbot.util.QueryLoader;

import java.util.List;

import static de.chojo.sadu.queries.api.call.Call.call;
import static de.chojo.sadu.queries.api.query.Query.query;
import static de.chojo.sadu.queries.converter.StandardValueConverter.INSTANT_TIMESTAMP;

public class GuildReceived extends GuildRanking {
    private static final String RANKING = QueryLoader.loadQuery("ranking", "guild", "received");
    private static final String PAGES = QueryLoader.loadQuery("ranking", "guild", "received_pages");

    public GuildReceived(Rankings rankings) {
        super(rankings, RankingType.RECEIVED);
    }

    @Override
    protected int pages(int pageSize, ReputationMode mode) {
        return query(PAGES)
                .single(call().bind("reset_date", resetDate(mode), INSTANT_TIMESTAMP)
                        .bind("page_size", pageSize)
                        .bind("guild_id", guildId())
                        .bind("date_init", mode.dateInit(), INSTANT_TIMESTAMP))
                .map(row -> row.getInt("count"))
                .first()
                .orElse(0);
    }

    @Override
    protected List<RankingEntry> getRankingPage(int pageSize, int page, ReputationMode mode) {
        return query(RANKING)
                .single(call().bind("reset_date", resetDate(mode), INSTANT_TIMESTAMP)
                        .bind("guild_id", guildId())
                        .bind("date_init", mode.dateInit(), INSTANT_TIMESTAMP)
                        .bind((long) page * pageSize)
                        .bind(pageSize))
                .map(RankingEntry::buildReceivedRanking)
                .all();
    }
}
