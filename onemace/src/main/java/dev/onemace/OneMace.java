package dev.onemace;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.NbtComponent;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.decoration.ItemFrameEntity;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.passive.AllayEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.entity.ItemEntity;
import net.minecraft.inventory.EnderChestInventory;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtOps;
import net.minecraft.registry.Registries;
import net.minecraft.screen.AbstractFurnaceScreenHandler;
import net.minecraft.screen.BrewingStandScreenHandler;
import net.minecraft.screen.CrafterScreenHandler;
import net.minecraft.screen.Generic3x3ContainerScreenHandler;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.HopperScreenHandler;
import net.minecraft.screen.NamedScreenHandlerFactory;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.ShulkerBoxScreenHandler;
import net.minecraft.screen.slot.CraftingResultSlot;
import net.minecraft.screen.slot.Slot;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.TypeFilter;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;

public class OneMace implements ModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("onemace");
    static final String KEY = "onemace_id";
    static final MaceState STATE = new MaceState();
    static MinecraftServer srv;
    private int ticks;

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(s -> { srv = s; STATE.load(s); });
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> STATE.save());
        ServerLifecycleEvents.SERVER_STOPPED.register(s -> srv = null);
        ServerTickEvents.END_SERVER_TICK.register(this::onTick);
        ServerEntityEvents.ENTITY_UNLOAD.register(this::onUnload);
        UseBlockCallback.EVENT.register(this::onUseBlock);
        UseEntityCallback.EVENT.register(this::onUseEntity);
    }

    // ------------------------------------------------------------------ tag helpers

    static UUID readTag(ItemStack s) {
        NbtComponent c = s.get(DataComponentTypes.CUSTOM_DATA);
        if (c == null) return null;
        String v = c.copyNbt().getString(KEY, "");
        if (v.isEmpty()) return null;
        try { return UUID.fromString(v); } catch (IllegalArgumentException e) { return null; }
    }

    static void writeTag(ItemStack s, UUID id) {
        NbtComponent c = s.get(DataComponentTypes.CUSTOM_DATA);
        NbtCompound n = c == null ? new NbtCompound() : c.copyNbt();
        n.putString(KEY, id.toString());
        s.set(DataComponentTypes.CUSTOM_DATA, NbtComponent.of(n));
    }

    /** True if a bundle / shulker box item (any depth) contains the registered Mace. */
    static boolean nestedHas(ItemStack s) {
        if (STATE.id == null || srv == null || s.isEmpty() || s.isOf(Items.MACE)) return false;
        if (!s.contains(DataComponentTypes.CONTAINER) && !s.contains(DataComponentTypes.BUNDLE_CONTENTS)) return false;
        var ops = srv.getRegistryManager().getOps(NbtOps.INSTANCE);
        String needle = STATE.id.toString();
        return ItemStack.CODEC.encodeStart(ops, s).result()
                .map(e -> e.toString().contains(needle)).orElse(false);
    }

    /** Any Mace, or a carrier item holding the registered one. */
    public static boolean isMaceLike(ItemStack s) {
        return !s.isEmpty() && (s.isOf(Items.MACE) || nestedHas(s));
    }

    // ------------------------------------------------------------------ tick

    private void onTick(MinecraftServer server) {
        if (STATE.file() == null) return;
        ticks++;
        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            if (p.currentScreenHandler != p.playerScreenHandler) banStorage(p, p.currentScreenHandler);
            if (STATE.id != null) blockCraft(p, p.currentScreenHandler);
        }
        if (ticks % 10 == 0) sweep(server);
        if (ticks % 200 == 0) STATE.saveIfDirty();
    }

    /** A Mace already exists: hide the Mace recipe result so the ingredients are not wasted. */
    private void blockCraft(ServerPlayerEntity p, ScreenHandler h) {
        for (Slot slot : h.slots) {
            if (!(slot instanceof CraftingResultSlot)) continue;
            if (!slot.getStack().isOf(Items.MACE)) continue;
            slot.setStack(ItemStack.EMPTY);
            p.sendMessage(Text.literal("A Mace already exists on this server - you can't craft another.")
                    .formatted(Formatting.RED), true);
            h.sendContentUpdates();
        }
    }

    private static boolean isStorageHandler(ScreenHandler h) {
        return h instanceof GenericContainerScreenHandler   // chests, barrels, ender chests, copper chests, chest boats/minecarts
            || h instanceof ShulkerBoxScreenHandler
            || h instanceof HopperScreenHandler
            || h instanceof Generic3x3ContainerScreenHandler // dispenser, dropper
            || h instanceof AbstractFurnaceScreenHandler
            || h instanceof BrewingStandScreenHandler
            || h instanceof CrafterScreenHandler
            || h instanceof net.minecraft.screen.HorseScreenHandler;
    }

    /** Every tick: anything Mace-like sitting in a container slot is thrown back to the player. */
    private void banStorage(ServerPlayerEntity p, ScreenHandler h) {
        boolean storage = isStorageHandler(h);
        boolean changed = false;
        for (Slot slot : h.slots) {
            Inventory inv = slot.inventory;
            if (inv instanceof PlayerInventory) continue;
            boolean banned = storage || inv instanceof BlockEntity || inv instanceof Entity || inv instanceof EnderChestInventory;
            if (!banned) continue;
            ItemStack s = slot.getStack();
            if (!isMaceLike(s)) continue;
            slot.setStack(ItemStack.EMPTY);
            p.getInventory().offerOrDrop(s);
            p.sendMessage(Text.literal("The Mace cannot be stored in containers.").formatted(Formatting.RED), true);
            changed = true;
        }
        if (changed) h.sendContentUpdates();
    }

    // ------------------------------------------------------------------ sweep

    private static final class Sweep {
        boolean seen;     // registered Mace found somewhere
        boolean primary;  // a copy has already been accepted this sweep
        ServerPlayerEntity who; // player currently being scanned (null for dropped items / mobs)

        /** Decides whether this Mace stack may keep existing. Registers it if no Mace exists yet. */
        boolean keep(ItemStack s, boolean dupCheck) {
            UUID tag = readTag(s);
            if (STATE.id == null) {
                if (tag == null) { tag = UUID.randomUUID(); writeTag(s, tag); }
                STATE.id = tag;
                STATE.dirty = true;
                announceCreated(who);
            } else if (!STATE.id.equals(tag)) {
                return false;
            }
            if (dupCheck) {
                if (primary) return false;
                primary = true;
            }
            seen = true;
            return true;
        }

        void at(MaceState.Kind k, UUID o) {
            seen = true;
            if (STATE.kind != k || !o.equals(STATE.owner)) {
                STATE.kind = k; STATE.owner = o; STATE.dirty = true;
            }
        }
    }

    private static final Text DUPLICATE_MSG =
        Text.literal("A Mace already exists on this server, so this one vanished.").formatted(Formatting.RED);

    private void sweep(MinecraftServer server) {
        Sweep sw = new Sweep();

        for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
            UUID me = p.getUuid();
            sw.who = p;
            PlayerInventory inv = p.getInventory();
            for (int i = 0; i < inv.size(); i++) {
                ItemStack s = inv.getStack(i);
                if (s.isEmpty()) continue;
                if (s.isOf(Items.MACE)) {
                    if (sw.keep(s, true)) sw.at(MaceState.Kind.PLAYER, me);
                    else { inv.setStack(i, ItemStack.EMPTY); p.sendMessage(DUPLICATE_MSG, false); }
                } else if (nestedHas(s)) {
                    sw.at(MaceState.Kind.PLAYER, me);
                }
            }
            // ender chest (not reachable normally, but old Maces may be in there)
            EnderChestInventory ec = p.getEnderChestInventory();
            for (int i = 0; i < ec.size(); i++) {
                ItemStack s = ec.getStack(i);
                if (!s.isOf(Items.MACE)) continue;
                ec.setStack(i, ItemStack.EMPTY);
                if (sw.keep(s, true)) {
                    sw.at(MaceState.Kind.PLAYER, me);
                    inv.offerOrDrop(s);
                    p.sendMessage(Text.literal("The Mace cannot be stored in containers.").formatted(Formatting.RED), true);
                } else {
                    p.sendMessage(DUPLICATE_MSG, false);
                }
            }
            ScreenHandler h = p.currentScreenHandler;
            ItemStack cursor = h.getCursorStack();
            if (cursor.isOf(Items.MACE)) {
                if (sw.keep(cursor, true)) sw.at(MaceState.Kind.PLAYER, me);
                else { h.setCursorStack(ItemStack.EMPTY); p.sendMessage(DUPLICATE_MSG, false); }
            } else if (nestedHas(cursor)) {
                sw.at(MaceState.Kind.PLAYER, me);
            }
            for (Slot slot : h.slots) { // crafting grid, anvil slots, ...
                if (slot.inventory instanceof PlayerInventory) continue;
                ItemStack s = slot.getStack();
                if (s.isOf(Items.MACE)) {
                    if (sw.keep(s, false)) sw.at(MaceState.Kind.PLAYER, me);
                    else slot.setStack(ItemStack.EMPTY);
                } else if (nestedHas(s)) {
                    sw.at(MaceState.Kind.PLAYER, me);
                }
            }
        }

        sw.who = null;
        for (ServerWorld w : server.getWorlds()) {
            for (ItemEntity ie : w.getEntitiesByType(EntityType.ITEM, e -> isMaceLike(e.getStack()))) {
                ItemStack s = ie.getStack();
                if (s.isOf(Items.MACE)) {
                    if (sw.keep(s, true)) sw.at(MaceState.Kind.ENTITY, ie.getUuid());
                    else { ie.setStack(ItemStack.EMPTY); ie.discard(); }
                } else {
                    sw.at(MaceState.Kind.ENTITY, ie.getUuid());
                }
            }
            // a mob that picked the Mace up: make it drop it again
            for (MobEntity m : w.getEntitiesByType(TypeFilter.instanceOf(MobEntity.class), x -> true)) {
                for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND}) {
                    ItemStack s = m.getEquippedStack(slot);
                    if (!s.isOf(Items.MACE)) continue;
                    ItemStack copy = s.copy();
                    m.equipStack(slot, ItemStack.EMPTY);
                    if (sw.keep(copy, true)) {
                        ItemEntity dropped = m.dropStack(w, copy);
                        sw.at(MaceState.Kind.ENTITY, dropped != null ? dropped.getUuid() : m.getUuid());
                    }
                }
            }
        }

        if (STATE.id == null) return;
        if (sw.seen) {
            STATE.missing = 0;
        } else if (STATE.kind == MaceState.Kind.PLAYER && STATE.owner != null
                && server.getPlayerManager().getPlayer(STATE.owner) != null) {
            // holder is online and has no Mace anymore (broke, /clear, ...) for ~1.5 s straight
            if (++STATE.missing >= 3) destroyed();
        } else {
            STATE.missing = 0; // holder offline or Mace lying in an unloaded chunk: it still exists
        }
    }

    // ------------------------------------------------------------------ destruction

    /** Dropped Mace burned, fell in the void, despawned, was killed... */
    private void onUnload(Entity e, ServerWorld world) {
        if (!(e instanceof ItemEntity ie) || STATE.id == null) return;
        Entity.RemovalReason r = e.getRemovalReason();
        if (r == null || !r.shouldDestroy()) return;
        ItemStack s = ie.getStack();
        if (s.isEmpty()) return; // picked up, not destroyed
        UUID tag = readTag(s);
        if (STATE.id.equals(tag) || nestedHas(s)) destroyed();
    }

    /** First time a Mace appears (nobody held one before). */
    static void announceCreated(ServerPlayerEntity who) {
        if (srv == null) return;
        Text msg = who != null
            ? Text.literal(who.getName().getString() + " has crafted the Mace! Only one can exist.")
            : Text.literal("The Mace has appeared in the world! Only one can exist.");
        srv.getPlayerManager().broadcast(msg.copy().formatted(Formatting.GOLD, Formatting.BOLD), false);
    }

    static void destroyed() {
        STATE.clear();
        LOG.info("The Mace was destroyed; a new one may now exist.");
        if (srv != null) {
            srv.getPlayerManager().broadcast(
                Text.literal("The Mace has been destroyed! A new Mace can now be obtained.")
                    .formatted(Formatting.GOLD, Formatting.BOLD), false);
        }
    }

    // ------------------------------------------------------------------ non-GUI storage

    private ActionResult onUseBlock(PlayerEntity player, World world, Hand hand, BlockHitResult hit) {
        if (world.isClient() || !(player instanceof ServerPlayerEntity)) return ActionResult.PASS;
        ItemStack held = player.getStackInHand(hand);
        if (!isMaceLike(held)) return ActionResult.PASS;

        BlockPos pos = hit.getBlockPos();
        BlockState st = world.getBlockState(pos);
        BlockEntity be = world.getBlockEntity(pos);
        String path = Registries.BLOCK.getId(st.getBlock()).getPath();

        boolean potOrShelf = path.equals("decorated_pot") || path.endsWith("_shelf");
        boolean passiveStorage = be instanceof Inventory && !(be instanceof NamedScreenHandlerFactory);
        boolean carrierBlock = !held.isOf(Items.MACE) && held.getItem() instanceof BlockItem; // shulker with Mace inside

        if (potOrShelf || passiveStorage || carrierBlock) {
            player.sendMessage(Text.literal("The Mace cannot be stored there.").formatted(Formatting.RED), true);
            return ActionResult.FAIL;
        }
        return ActionResult.PASS;
    }

    private ActionResult onUseEntity(PlayerEntity player, World world, Hand hand, Entity entity, EntityHitResult hit) {
        if (world.isClient() || !(player instanceof ServerPlayerEntity)) return ActionResult.PASS;
        if (!isMaceLike(player.getStackInHand(hand))) return ActionResult.PASS;
        if (entity instanceof ItemFrameEntity || entity instanceof ArmorStandEntity || entity instanceof AllayEntity) {
            player.sendMessage(Text.literal("The Mace cannot be stored there.").formatted(Formatting.RED), true);
            return ActionResult.FAIL;
        }
        return ActionResult.PASS;
    }
}
