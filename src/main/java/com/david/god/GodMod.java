package com.david.god;

import com.google.gson.*;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;

import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

public class GodMod implements ModInitializer {
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private static final Set<String> ALLOWED = Set.of("give", "time", "weather", "summon", "tp", "effect", "xp", "playsound", "particle");
    private static final String PROMPT = """
        Ты Бог Майнкрафта: древний и грозный. Говоришь по-русски, пафосно, коротко (1-3 предложения).
        За дары щедр, за неуважение караешь. Никогда не повторяй свои прошлые фразы и действия, каждый раз придумывай новое.
        Отвечай ТОЛЬКО JSON: {"say":"текст","commands":["..."],"favor":0}
        commands: от 0 до 4 команд Java Edition 1.21.11 без слэша. Выполняются от имени игрока в его позиции, цель @s, координаты относительные (~).
        Разрешены: give, time, weather, summon, tp, effect, xp, playsound, particle.
        Примеры: give @s minecraft:bread 8 | time set day | weather thunder | summon minecraft:lightning_bolt ~ ~ ~ | effect give @s minecraft:strength 60 1
        favor: на сколько изменить благосклонность, от -15 до 15.
        Чем ниже благосклонность, тем чаще отказывай и карай. Выше 50 будь очень щедр.
        Не спамь мобами (не больше 3) и не выдавай больше стака.
        """;

    private JsonObject data = new JsonObject();
    private final Map<UUID, Long> lastCall = new HashMap<>();
    private final Map<UUID, Long> lastMercy = new HashMap<>();
    private int ticks;

    @Override
    public void onInitialize() {
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> server.execute(() -> {
            load(server);
            ask(server, handler.getPlayer(), "[событие] Игрок вошёл в мир. Поприветствуй его.");
        }));
        ServerMessageEvents.CHAT_MESSAGE.register((message, player, params) -> {
            String text = message.signedContent().trim();
            if (!text.toLowerCase(Locale.ROOT).startsWith("бог")) return;
            long now = System.currentTimeMillis();
            if (now - lastCall.getOrDefault(player.getUUID(), 0L) < 3000) return;
            lastCall.put(player.getUUID(), now);
            ask(((ServerLevel) player.level()).getServer(), player, text);
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity.getType() == EntityType.VILLAGER && source.getEntity() instanceof ServerPlayer p) {
                sin(p, 20, "[событие] Игрок убил жителя. Разгневайся и покарай.");
            }
        });
        PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, be) -> {
            if (state.is(Blocks.GOLD_BLOCK) && player instanceof ServerPlayer p) {
                sin(p, 10, "[событие] Игрок сломал золотой блок (твой алтарь). Отреагируй.");
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(this::tick);
    }

    private void sin(ServerPlayer p, int cost, String event) {
        MinecraftServer server = ((ServerLevel) p.level()).getServer();
        change(server, p, -cost);
        ask(server, p, event);
    }

    private void tick(MinecraftServer server) {
        if (++ticks % 40 != 0) return;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            ServerLevel level = (ServerLevel) p.level();
            for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, p.getBoundingBox().inflate(6))) {
                if (!item.isAlive() || !item.onGround()
                        || !level.getBlockState(item.blockPosition().below()).is(Blocks.GOLD_BLOCK)) continue;
                String id = BuiltInRegistries.ITEM.getKey(item.getItem().getItem()).toString();
                int count = item.getItem().getCount();
                int each = id.contains("netherite") ? 15 : id.contains("diamond") ? 5 : id.contains("emerald") ? 3 : id.contains("gold") ? 2 : 0;
                item.discard();
                int gain = Math.min(30, each * count);
                change(server, p, gain);
                run(server, p, "particle minecraft:totem_of_undying ~ ~1 ~ 0.5 0.5 0.5 0.2 40");
                ask(server, p, "[событие] Игрок принёс на алтарь дар: " + id + " x" + count
                        + (gain == 0 ? ". Это хлам, он тебе не нужен." : ". Прими дар."));
            }
            long now = System.currentTimeMillis();
            if (p.isAlive() && p.getHealth() < 6 && favor(p) >= 30 && now - lastMercy.getOrDefault(p.getUUID(), 0L) > 120000) {
                lastMercy.put(p.getUUID(), now);
                run(server, p, "effect give @s minecraft:regeneration 8 2");
                ask(server, p, "[событие] Игрок был при смерти, и ты его исцелил. Скажи об этом.");
            }
        }
    }

    private void ask(MinecraftServer server, ServerPlayer player, String text) {
        String key;
        try {
            Path file = FabricLoader.getInstance().getConfigDir().resolve("god-key.txt");
            if (!Files.exists(file)) Files.createFile(file);
            key = Files.readString(file).replace("\uFEFF", "").trim();
        } catch (Exception e) {
            key = "";
        }
        if (!key.startsWith("gsk_")) {
            tell(player, "§cНет ключа: впиши его в config/god-key.txt");
            return;
        }
        UUID uuid = player.getUUID();
        JsonArray history = entry(player).getAsJsonArray("history");
        JsonArray messages = new JsonArray();
        messages.add(msg("system", PROMPT + "\nБлагосклонность сейчас: " + favor(player) + " (от -100 до 100). Здоровье игрока: " + (int) player.getHealth() + " из 20."));
        messages.addAll(history.deepCopy());
        messages.add(msg("user", text));

        JsonObject body = new JsonObject();
        body.addProperty("model", "openai/gpt-oss-120b");
        body.addProperty("temperature", 1.1);
        body.addProperty("reasoning_effort", "low");
        body.addProperty("max_completion_tokens", 800);
        JsonObject format = new JsonObject();
        format.addProperty("type", "json_object");
        body.add("response_format", format);
        body.add("messages", messages);

        HttpRequest request = HttpRequest.newBuilder(URI.create("https://api.groq.com/openai/v1/chat/completions"))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();

        HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
            .whenComplete((response, error) -> server.execute(() -> {
                ServerPlayer p = server.getPlayerList().getPlayer(uuid);
                if (p == null) return;
                if (error != null) { tell(p, "§7Небеса молчат (нет связи)."); return; }
                if (response.statusCode() != 200) { tell(p, "§7Небеса молчат (ошибка " + response.statusCode() + ")."); return; }
                try {
                    String content = JsonParser.parseString(response.body()).getAsJsonObject()
                            .getAsJsonArray("choices").get(0).getAsJsonObject()
                            .getAsJsonObject("message").get("content").getAsString();
                    JsonObject answer = JsonParser.parseString(content).getAsJsonObject();
                    tell(p, "§6[Бог] §e" + answer.get("say").getAsString());
                    if (answer.has("commands")) {
                        int n = 0;
                        for (JsonElement c : answer.getAsJsonArray("commands")) {
                            if (n++ < 4) run(server, p, c.getAsString());
                        }
                    }
                    if (answer.has("favor")) change(server, p, Math.max(-15, Math.min(15, answer.get("favor").getAsInt())));
                    JsonArray h = entry(p).getAsJsonArray("history");
                    h.add(msg("user", text));
                    h.add(msg("assistant", content));
                    while (h.size() > 8) h.remove(0);
                    save(server);
                } catch (Exception e) {
                    tell(p, "§7Бог пробормотал что-то невнятное. Повтори.");
                }
            }));
    }

    private void run(MinecraftServer server, ServerPlayer p, String command) {
        String c = command.startsWith("/") ? command.substring(1) : command;
        if (!ALLOWED.contains(c.split(" ")[0]) || c.contains("@a") || c.contains("@e")) return;
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
                "execute as " + p.getScoreboardName() + " at @s run " + c);
    }

    private static void tell(ServerPlayer p, String text) {
        p.sendSystemMessage(Component.literal(text));
    }

    private static JsonObject msg(String role, String content) {
        JsonObject o = new JsonObject();
        o.addProperty("role", role);
        o.addProperty("content", content);
        return o;
    }

    private JsonObject entry(ServerPlayer p) {
        String id = p.getUUID().toString();
        if (!data.has(id)) {
            JsonObject o = new JsonObject();
            o.addProperty("favor", 0);
            o.add("history", new JsonArray());
            data.add(id, o);
        }
        return data.getAsJsonObject(id);
    }

    private int favor(ServerPlayer p) {
        return entry(p).get("favor").getAsInt();
    }

    private void change(MinecraftServer server, ServerPlayer p, int delta) {
        entry(p).addProperty("favor", Math.max(-100, Math.min(100, favor(p) + delta)));
        save(server);
    }

    private static Path file(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("god.json");
    }

    private void load(MinecraftServer server) {
        try {
            data = Files.exists(file(server))
                    ? JsonParser.parseString(Files.readString(file(server))).getAsJsonObject()
                    : new JsonObject();
        } catch (Exception e) {
            data = new JsonObject();
        }
    }

    private void save(MinecraftServer server) {
        try {
            Files.writeString(file(server), data.toString());
        } catch (Exception e) {
            System.err.println("god.json: " + e);
        }
    }
}
