/*
 *     SPDX-License-Identifier: AGPL-3.0-only
 *
 *     Copyright (C) RainbowDashLabs and Contributor
 */
package de.chojo.repbot.listener.voting;

import de.chojo.jdautil.localization.ILocalizer;
import de.chojo.jdautil.localization.util.LocaleProvider;
import de.chojo.jdautil.localization.util.LocalizedEmbedBuilder;
import de.chojo.jdautil.localization.util.Replacement;
import de.chojo.jdautil.parsing.Verifier;
import de.chojo.repbot.analyzer.results.match.ThankType;
import de.chojo.repbot.config.Configuration;
import de.chojo.repbot.dao.access.guild.settings.Settings;
import de.chojo.repbot.dao.provider.GuildRepository;
import de.chojo.repbot.service.reputation.ReputationContext;
import de.chojo.repbot.service.reputation.ReputationService;
import de.chojo.repbot.service.reputation.SubmitResult;
import de.chojo.repbot.service.reputation.SubmitResultType;
import de.chojo.repbot.util.PermissionErrorHandler;
import net.dv8tion.jda.api.Permission;
import net.dv8tion.jda.api.components.actionrow.ActionRow;
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent;
import net.dv8tion.jda.api.components.buttons.Button;
import net.dv8tion.jda.api.components.buttons.ButtonStyle;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.exceptions.ErrorHandler;
import net.dv8tion.jda.api.exceptions.ErrorResponseException;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.requests.ErrorResponse;
import net.dv8tion.jda.api.requests.RestAction;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;

import java.awt.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static org.slf4j.LoggerFactory.getLogger;

public class ReputationVoteListener extends ListenerAdapter {
    private static final Logger log = getLogger(ReputationVoteListener.class);
    private static final ActionRowChildComponent DELETE =
            Button.of(ButtonStyle.DANGER, "vote:delete", Emoji.fromUnicode("🗑️"));
    private static final int APPLICATION_NOT_AUTHORIZED = 20062;
    private static final Pattern VOTE = Pattern.compile("vote:(?<id>\\d*?)");
    private final GuildRepository guildRepository;
    private final ReputationService reputationService;
    private final ILocalizer loc;
    private final Configuration configuration;
    private final Map<Long, VoteRequest> voteRequests = new ConcurrentHashMap<>();

    public ReputationVoteListener(
            GuildRepository guildRepository,
            ReputationService reputationService,
            ILocalizer localizer,
            Configuration configuration) {
        this.guildRepository = guildRepository;
        this.reputationService = reputationService;
        loc = localizer;
        this.configuration = configuration;
    }

    @Override
    public void onButtonInteraction(@NotNull ButtonInteractionEvent event) {
        var voteRequest = voteRequests.get(event.getMessageIdLong());
        if (voteRequest == null) return;
        if (event.getButton().getCustomId() == null) return;
        if (!event.isFromGuild()) return;

        var matcher = VOTE.matcher(event.getButton().getCustomId());
        if (!matcher.find()) return;
        if (!event.isAcknowledged()) {
            event.deferEdit().complete();
        }
        if (!Verifier.equalSnowflake(voteRequest.member(), event.getMember())) {
            event.getHook()
                    .sendMessage(loc.localize("error.notYourEmbed", event.getGuild()))
                    .setEphemeral(true)
                    .queue(
                            RestAction.getDefaultSuccess(),
                            ErrorResponseException.ignore(ErrorResponse.UNKNOWN_MESSAGE));
            return;
        }
        if ("vote:delete".equals(event.getButton().getCustomId())) {
            event.getMessage()
                    .delete()
                    .queue(
                            RestAction.getDefaultSuccess(),
                            ErrorResponseException.ignore(ErrorResponse.UNKNOWN_MESSAGE));
            voteRequests.remove(event.getMessageIdLong());
            return;
        }

        var target = voteRequest.getTarget(event.getButton().getCustomId());

        if (target.isEmpty() || !voteRequest.canVote()) return;

        if (reputationService
                        .submitReputation(
                                event.getGuild(),
                                event.getMember(),
                                target.get(),
                                ReputationContext.fromMessage(voteRequest.refMessage()),
                                null,
                                ThankType.EMBED)
                        .type()
                == SubmitResultType.SUCCESS) {
            voteRequest.voted();
            voteRequest.remove(event.getButton().getCustomId());
            voteRequest
                    .voteMessage()
                    .editMessageEmbeds(voteRequest.getNewEmbed(loc.localize(
                            "listener.messages.request.descrThank",
                            event.getGuild(),
                            Replacement.create("MORE", voteRequest.remainingVotes()))))
                    .setComponents(getComponentRows(voteRequest.components()))
                    .queue(suc -> {}, ErrorResponseException.ignore(ErrorResponse.UNKNOWN_MESSAGE));
            if (voteRequest.remainingVotes() == 0) {
                voteRequest
                        .voteMessage()
                        .editMessageEmbeds(voteRequest.getNewEmbed(loc.localize(
                                "listener.messages.request.descrThank",
                                event.getGuild(),
                                Replacement.create("MORE", voteRequest.remainingVotes()))))
                        .setComponents(Collections.emptyList())
                        .queue(
                                RestAction.getDefaultSuccess(),
                                ErrorResponseException.ignore(ErrorResponse.ILLEGAL_OPERATION_ARCHIVED_THREAD));
                voteRequest
                        .voteMessage()
                        .delete()
                        .queueAfter(
                                5,
                                TimeUnit.SECONDS,
                                suc -> voteRequests.remove(
                                        voteRequest.voteMessage().getIdLong()),
                                ErrorResponseException.ignore(ErrorResponse.UNKNOWN_MESSAGE));
            }
        }
    }

    public void registerVote(Message message, List<Member> members, Settings settings) {
        if (PermissionErrorHandler.assertAndHandle(
                guildRepository.guild(message.getGuild()),
                message.getGuildChannel(),
                loc.context(LocaleProvider.guild(message.getGuild())),
                configuration,
                "Start Reputation Vote",
                message.getAuthor(),
                Permission.MESSAGE_SEND,
                Permission.MESSAGE_EMBED_LINKS)) {
            return;
        }

        var builder = new LocalizedEmbedBuilder(loc, message.getGuild())
                .setTitle("listener.messages.request.title")
                .setDescription("listener.messages.request.descr")
                .setColor(Color.orange)
                .setFooter(loc.localize("messages.destruction", message.getGuild(), Replacement.create("MIN", 1)));

        Map<String, VoteComponent> components = new LinkedHashMap<>();

        for (var member : members) {
            var id = "vote:" + member.getIdLong();
            components.put(
                    id, new VoteComponent(member, Button.of(ButtonStyle.PRIMARY, id, member.getEffectiveName())));
        }

        var componentRows = getComponentRows(
                components.values().stream().map(VoteComponent::component).toList());

        var maxMessageReputation = guildRepository
                .guild(message.getGuild())
                .settings()
                .abuseProtection()
                .maxMessageReputation();

        int remaining;
        if (settings.abuseProtection().isDonorLimit()) {
            remaining = Math.min(
                    maxMessageReputation,
                    settings.abuseProtection().maxGiven()
                            - settings.repGuild()
                                    .reputation()
                                    .user(message.getMember())
                                    .countGiven());
            if (remaining == 0) {
                // TODO: Probably checked earlier in message listener already. Prob needs further investigation.
                settings.repGuild()
                        .reputation()
                        .analyzer()
                        .log(ReputationContext.fromMessage(message), SubmitResult.of(SubmitResultType.DONOR_LIMIT));
                return;
            }
        } else {
            remaining = maxMessageReputation;
        }

        message.replyEmbeds(builder.build())
                .addComponents(componentRows)
                .queue(
                        voteMessage -> {
                            voteRequests.put(
                                    voteMessage.getIdLong(),
                                    new VoteRequest(
                                            message.getMember(),
                                            builder,
                                            voteMessage,
                                            message,
                                            components,
                                            Math.min(remaining, members.size())));
                            voteMessage
                                    .delete()
                                    .queueAfter(
                                            1,
                                            TimeUnit.MINUTES,
                                            submit -> voteRequests.remove(voteMessage.getIdLong()),
                                            ErrorResponseException.ignore(
                                                    ErrorResponse.UNKNOWN_MESSAGE,
                                                    ErrorResponse.UNKNOWN_CHANNEL,
                                                    ErrorResponse.ILLEGAL_OPERATION_ARCHIVED_THREAD));
                        },
                        new ErrorHandler()
                                .handle(
                                        ErrorResponseException.class,
                                        ReputationVoteListener::isApplicationNotAuthorized,
                                        e -> logUnauthorizedReply(message, e)));
    }

    private static boolean isApplicationNotAuthorized(ErrorResponseException e) {
        return e.getErrorCode() == APPLICATION_NOT_AUTHORIZED;
    }

    private static void logUnauthorizedReply(Message message, ErrorResponseException e) {
        log.debug(
                "Vote request reply rejected with {} on guild {} channel {} ({}) message {} type {} flags {} reference {} interaction {}: {}",
                e.getErrorCode(),
                message.getGuildIdLong(),
                message.getChannelIdLong(),
                message.getChannelType(),
                message.getIdLong(),
                message.getType(),
                message.getFlagsRaw(),
                message.getMessageReference() != null,
                message.getInteractionMetadata() != null,
                e.getMeaning());
    }

    private List<ActionRow> getComponentRows(List<ActionRowChildComponent> components) {
        var comp = new ArrayList<>(components);
        comp.add(DELETE);

        return ActionRow.partitionOf(comp);
    }
}
