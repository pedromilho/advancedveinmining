package br.pedro.hytale.veinminer;

import com.hypixel.hytale.common.plugin.PluginIdentifier;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.system.tick.TickingSystem;
import com.hypixel.hytale.math.matrix.Matrix4dUtil;
import com.hypixel.hytale.protocol.DebugShape;
import com.hypixel.hytale.protocol.Opacity;
import com.hypixel.hytale.protocol.packets.player.DisplayDebug;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.BlockType;
import com.hypixel.hytale.server.core.entity.movement.MovementStatesComponent;
import com.hypixel.hytale.server.core.inventory.InventoryComponent;
import com.hypixel.hytale.server.core.modules.debug.DebugUtils;
import com.hypixel.hytale.server.core.plugin.PluginManager;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.ChunkStore;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.hypixel.hytale.server.core.util.TargetUtil;
import org.joml.Matrix4d;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.WeakHashMap;

import static br.pedro.hytale.veinminer.VeinTraversal.Position;

final class MiningVisuals extends TickingSystem<EntityStore> {
    static final PluginIdentifier LUCKY = new PluginIdentifier("Buuz135", "LuckyMining");
    private static final long FRAME_NANOS = 100_000_000;
    private static final float FRAME_SECONDS = 0.14f;
    private static final long MAX_PROJECTION_INTERVAL_NANOS = 50_000_000;
    private static final float PROJECTION_PACKET_MARGIN_SECONDS = 0.008f;
    private static final long VEIN_PREVIEW_NANOS = 125_000_000;
    private static final float LUCKY_SECONDS = 3f;
    private static final int LUCKY_DISTANCE = 24;
    private static final double PROJECTION_CLEARANCE = 0.06;
    private static final double RAY_BOUNDARY_OFFSET = 0.001;
    private static final double MIN_PROJECTION_DISTANCE = 0.15;
    private static final double MIN_MOVING_PROJECTION_DISTANCE = 0.65;
    private static final Vector3fc GREEN = new Vector3f(0.18f, 1f, 0.28f);
    private static final Set<Edge> BLOCK_EDGES = blockEdges(new Position(0, 0, 0));
    private final SettingsRepository settings;
    private final Map<World, WorldVisuals> worlds = Collections.synchronizedMap(new WeakHashMap<>());

    private static final class WorldVisuals {
        long nextFrame;
        final Map<Position, LuckyMark> lucky = new HashMap<>();
        final Map<PlayerRef, VeinPreview> previews = new WeakHashMap<>();
    }

    private record LuckyMark(long created, int blockId, Set<Edge> edges) {}

    private record VeinPreview(Position origin, int blockId, int radius, long expires, Set<Edge> edges,
                               List<Position> blocks) {}

    MiningVisuals(SettingsRepository settings) {
        this.settings = settings;
    }

    static boolean luckyAvailable() {
        var plugin = PluginManager.get().getPlugin(LUCKY);
        return plugin != null && plugin.isEnabled();
    }

    void markLuckyOre(World world, Position position, int blockId) {
        var marks = worldVisuals(world).lucky;
        if (marks.size() < 128 || marks.containsKey(position)) {
            marks.put(position, new LuckyMark(System.nanoTime(), blockId, blockEdges(position)));
        }
    }

    private WorldVisuals worldVisuals(World world) {
        return worlds.computeIfAbsent(world, ignored -> new WorldVisuals());
    }

    @Override
    public void tick(float dt, int index, Store<EntityStore> store) {
        World world = store.getExternalData().getWorld();
        if (world.getPlayerRefs().isEmpty()) return;
        var visuals = worldVisuals(world);
        long now = System.nanoTime();
        boolean normalFrame = now >= visuals.nextFrame;
        int tickNanos = Math.max(1, world.getTickStepNanos());
        long projectionIntervalTicks = Math.max(1, MAX_PROJECTION_INTERVAL_NANOS / tickNanos);
        boolean projectionFrame = world.getTick() % projectionIntervalTicks == 0;
        if (!normalFrame && !projectionFrame) return;
        if (normalFrame) visuals.nextFrame = now + FRAME_NANOS;
        float projectionSeconds = projectionIntervalTicks * tickNanos * 1e-9f + PROJECTION_PACKET_MARGIN_SECONDS;
        var chunks = world.getChunkStore();
        if (normalFrame) {
            visuals.lucky.entrySet().removeIf(entry -> {
                var mark = entry.getValue();
                return (now - mark.created()) * 1e-9 >= LUCKY_SECONDS
                    || VeinMiningSystem.blockAt(chunks, entry.getKey()) != mark.blockId();
            });
        }
        for (PlayerRef player : world.getPlayerRefs()) {
            var ref = player.getReference();
            if (ref == null || !ref.isValid() || ref.getStore() != store) continue;
            PlayerSettings config = settings.get(player.getUuid());
            boolean projectLucky = projectionFrame && config.luckyOutline() && config.luckyThroughBlocks()
                && !visuals.lucky.isEmpty();
            boolean projectVein = projectionFrame && config.veinOutline() && config.veinThroughBlocks();
            var projection = projectVein || projectLucky ? Projection.from(chunks, player, store, projectionSeconds) : null;
            if (config.veinOutline() && (normalFrame || projectVein))
                drawVein(chunks, store, player, config, visuals, now, normalFrame, projectVein ? projection : null);
            if (config.luckyOutline() && (normalFrame || projectLucky))
                drawLucky(player, visuals, now, normalFrame, projectLucky ? projection : null);
        }
    }

    private static void drawVein(ChunkStore chunks, Store<EntityStore> store, PlayerRef player, PlayerSettings config,
                                 WorldVisuals visuals, long now, boolean normalFrame, Projection projection) {
        var ref = player.getReference();
        if (!VeinMiningSystem.activationHeld(ref, store, config)) return;
        var tool = InventoryComponent.getItemInHand(store, ref);
        if (!VeinMiningSystem.usableTool(tool, config)) return;
        var target = TargetUtil.getTargetBlock(ref, 5.0, store);
        if (target == null) return;
        var origin = new Position(target.x, target.y, target.z);
        int id = VeinMiningSystem.blockAt(chunks, origin);
        if (id <= BlockType.EMPTY_ID) return;
        BlockType type = BlockType.getAssetMap().getAsset(id);
        if (type == null || !AssetRules.allows(config, tool.getItem(), type)) return;
        var preview = visuals.previews.get(player);
        if (preview == null || now >= preview.expires() || !preview.origin().equals(origin)
            || preview.blockId() != id || preview.radius() != config.radius()) {
            var edges = new HashSet<Edge>();
            var blocks = new ArrayList<Position>();
            addEdges(edges, origin);
            blocks.add(origin);
            VeinTraversal.mine(origin, VeinMiningSystem.LIMIT,
                p -> VeinTraversal.withinRadius(origin, p, config.radius()) && VeinMiningSystem.blockAt(chunks, p) == id,
                p -> {
                    addEdges(edges, p);
                    blocks.add(p);
                    return true;
                }, () -> true);
            preview = new VeinPreview(origin, id, config.radius(), now + VEIN_PREVIEW_NANOS, edges, blocks);
            visuals.previews.put(player, preview);
        }
        if (normalFrame) drawEdges(player, preview.edges(), DebugUtils.COLOR_WHITE, 1f, 0.014);
        if (projection != null) {
            for (var block : preview.blocks()) drawProjection(player, block, DebugUtils.COLOR_WHITE, 1f, 0.014, projection);
        }
    }

    private static void drawLucky(PlayerRef player, WorldVisuals visuals, long now, boolean normalFrame,
                                  Projection projection) {
        var eye = player.getTransform().getPosition();
        visuals.lucky.forEach((p, mark) -> {
            if (eye.distanceSquared(p.x() + .5, p.y() + .5, p.z() + .5) > LUCKY_DISTANCE * LUCKY_DISTANCE) return;
            float age = (now - mark.created()) * 1e-9f;
            float opacity = Math.clamp(Math.min(age / .35f, (LUCKY_SECONDS - age) / .7f), 0f, 1f);
            if (opacity <= 0) return;
            if (normalFrame) drawEdges(player, mark.edges(), GREEN, opacity, 0.028);
            if (projection != null) drawProjection(player, p, GREEN, opacity, 0.028, projection);
        });
    }

    private static void drawEdges(PlayerRef player, Set<Edge> edges, Vector3fc color, float opacity, double thickness) {
        for (var edge : edges) {
            drawEdge(player, edge, color, opacity, thickness, FRAME_SECONDS, 1, 0, 0, 0);
        }
    }

    private enum Axis { X, Y, Z }

    private record Edge(int x, int y, int z, Axis axis) {}

    private static Set<Edge> blockEdges(Position block) {
        var edges = new HashSet<Edge>();
        addEdges(edges, block);
        return edges;
    }

    private static void addEdges(Set<Edge> edges, Position block) {
        for (int a = 0; a <= 1; a++) {
            for (int b = 0; b <= 1; b++) {
                edges.add(new Edge(block.x(), block.y() + a, block.z() + b, Axis.X));
                edges.add(new Edge(block.x() + a, block.y(), block.z() + b, Axis.Y));
                edges.add(new Edge(block.x() + a, block.y() + b, block.z(), Axis.Z));
            }
        }
    }

    private record Projection(ChunkStore chunks, Vector3d eye, Vector3d forward, boolean moving, float lifetime) {
        static Projection from(ChunkStore chunks, PlayerRef player, Store<EntityStore> store, float lifetime) {
            var ref = player.getReference();
            var look = TargetUtil.getLook(ref, store);
            var component = store.getComponent(ref, MovementStatesComponent.getComponentType());
            var movement = component == null ? null : component.getMovementStates();
            boolean moving = movement != null && (!movement.horizontalIdle || movement.jumping || movement.falling
                || movement.climbing || movement.swimming || movement.gliding);
            return new Projection(chunks, look.getPosition(), look.getDirection(), moving, lifetime);
        }
    }

    private static boolean opaqueBlock(int id) {
        if (id <= BlockType.EMPTY_ID) return false;
        var block = BlockType.getAssetMap().getAsset(id);
        return block != null && block.getOpacity() == Opacity.Solid;
    }

    private static void drawProjection(PlayerRef player, Position block, Vector3fc color, float opacity,
                                       double thickness, Projection projection) {
        var eye = projection.eye();
        double dx = block.x() + .5 - eye.x;
        double dy = block.y() + .5 - eye.y;
        double dz = block.z() + .5 - eye.z;
        double depth = projection.forward().dot(dx, dy, dz);
        double distanceSquared = dx * dx + dy * dy + dz * dz;
        if (depth <= PROJECTION_CLEARANCE || distanceSquared > depth * depth * 12) return;

        double distance = Math.sqrt(distanceSquared);
        double rayX = dx / distance;
        double rayY = dy / distance;
        double rayZ = dz / distance;
        var hit = TargetUtil.getTargetLocation(projection.chunks(), MiningVisuals::opaqueBlock,
            eye.x, eye.y, eye.z, rayX, rayY, rayZ, distance - PROJECTION_CLEARANCE);
        if (hit == null) return;
        double hitX = Math.floor(hit.x + rayX * RAY_BOUNDARY_OFFSET);
        double hitY = Math.floor(hit.y + rayY * RAY_BOUNDARY_OFFSET);
        double hitZ = Math.floor(hit.z + rayZ * RAY_BOUNDARY_OFFSET);
        boolean ownBlock = hitX == block.x() && hitY == block.y() && hitZ == block.z();

        double wallDistance = (hit.x - eye.x) * rayX + (hit.y - eye.y) * rayY + (hit.z - eye.z) * rayZ;
        double minimumDistance = projection.moving() ? MIN_MOVING_PROJECTION_DISTANCE : MIN_PROJECTION_DISTANCE;
        double frontOfWall = wallDistance - PROJECTION_CLEARANCE;
        if (frontOfWall < minimumDistance || wallDistance >= distance - PROJECTION_CLEARANCE) return;

        // Use the wall's entry plane so the entire scaled outline stays in front at oblique angles.
        double scale;
        if (hitX != Math.floor(hit.x - rayX * RAY_BOUNDARY_OFFSET)) {
            scale = (Math.abs(hit.x - eye.x) - PROJECTION_CLEARANCE) / (Math.abs(dx) + .5 + thickness);
        } else if (hitY != Math.floor(hit.y - rayY * RAY_BOUNDARY_OFFSET)) {
            scale = (Math.abs(hit.y - eye.y) - PROJECTION_CLEARANCE) / (Math.abs(dy) + .5 + thickness);
        } else if (hitZ != Math.floor(hit.z - rayZ * RAY_BOUNDARY_OFFSET)) {
            scale = (Math.abs(hit.z - eye.z) - PROJECTION_CLEARANCE) / (Math.abs(dz) + .5 + thickness);
        } else {
            return;
        }
        if (scale <= 0 || scale >= 1) return;
        double offsetX = eye.x + (block.x() - eye.x) * scale;
        double offsetY = eye.y + (block.y() - eye.y) * scale;
        double offsetZ = eye.z + (block.z() - eye.z) * scale;
        for (var edge : BLOCK_EDGES) {
            if (ownBlock && onVisibleFace(edge, block, eye)) continue;
            drawEdge(player, edge, color, opacity, thickness, projection.lifetime(), scale, offsetX, offsetY, offsetZ);
        }
    }

    private static boolean onVisibleFace(Edge edge, Position block, Vector3d eye) {
        return (edge.axis() != Axis.X && onFacingSide(edge.x(), block.x(), eye.x))
            || (edge.axis() != Axis.Y && onFacingSide(edge.y(), block.y(), eye.y))
            || (edge.axis() != Axis.Z && onFacingSide(edge.z(), block.z(), eye.z));
    }

    private static boolean onFacingSide(int edgeOffset, int blockCoordinate, double eyeCoordinate) {
        return edgeOffset == 0 ? eyeCoordinate < blockCoordinate : eyeCoordinate > blockCoordinate + 1.0;
    }

    private static void drawEdge(PlayerRef player, Edge edge, Vector3fc color, float opacity, double thickness,
                                 float lifetime, double scale, double offsetX, double offsetY, double offsetZ) {
        double x = edge.axis() == Axis.X ? 1 : 0;
        double y = edge.axis() == Axis.Y ? 1 : 0;
        double z = edge.axis() == Axis.Z ? 1 : 0;
        double centerX = offsetX + (edge.x() + x * .5) * scale;
        double centerY = offsetY + (edge.y() + y * .5) * scale;
        double centerZ = offsetZ + (edge.z() + z * .5) * scale;
        var transform = new Matrix4d().translation(centerX, centerY, centerZ)
            .scale((x + thickness) * scale, (y + thickness) * scale, (z + thickness) * scale);
        player.getPacketHandler().writeNoCache(new DisplayDebug(DebugShape.Cube, Matrix4dUtil.asFloatData(transform),
            color, lifetime, (byte) DebugUtils.FLAG_NO_WIREFRAME, null, opacity, null));
    }
}
