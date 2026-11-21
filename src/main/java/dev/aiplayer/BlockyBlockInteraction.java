package dev.aiplayer;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlastFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.SmokerBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Comparator;

/**
 * Safe, generic inventory interaction for vanilla and modded block entities
 * that expose Minecraft's standard Container interface.
 */
public final class BlockyBlockInteraction {
    private static final int SEARCH_RADIUS = 5;

    private BlockyBlockInteraction() {}

    public static String serviceNearestFurnace(SimpleContainer inventory,
                                                ServerLevel level,
                                                BlockPos origin) {
        AbstractFurnaceBlockEntity furnace = BlockPos.betweenClosedStream(
                        origin.offset(-SEARCH_RADIUS, -2, -SEARCH_RADIUS),
                        origin.offset(SEARCH_RADIUS, 2, SEARCH_RADIUS))
                .map(level::getBlockEntity)
                .filter(entity -> entity instanceof AbstractFurnaceBlockEntity)
                .map(entity -> (AbstractFurnaceBlockEntity) entity)
                .min(Comparator.comparingDouble(entity ->
                        entity.getBlockPos().distToCenterSqr(origin.getX() + 0.5,
                                origin.getY() + 0.5, origin.getZ() + 0.5)))
                .orElse(null);

        if (furnace == null) return "Поруч не знайшов пічку.";

        int taken = moveSlotToInventory(furnace, 2, inventory);
        int inputAdded = 0;
        int fuelAdded = 0;

        // Use the recipe type that matches the vanilla furnace variant. Recipe lookup
        // prevents arbitrary items from being placed into the input slot.
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty() || !furnace.canPlaceItem(0, stack)) continue;

            ItemStack result = getCookingResult(furnace, level, stack);
            if (result.isEmpty() || !canFitFurnaceOutput(furnace, result)) continue;

            inputAdded = insertIntoSlot(inventory, slot, furnace, 0);
            if (inputAdded > 0) break;
        }

        // Keep recipe ingredients (for example logs) out of the fuel slot so they
        // are not accidentally burned instead of being processed as input.
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack stack = inventory.getItem(slot);
            if (stack.isEmpty() || !level.fuelValues().isFuel(stack)
                    || !getCookingResult(furnace, level, stack).isEmpty()) continue;
            fuelAdded += insertIntoSlot(inventory, slot, furnace, 1);
            if (fuelAdded > 0) break;
        }

        furnace.setChanged();
        if (taken == 0 && inputAdded == 0 && fuelAdded == 0) {
            return "Знайшов пічку, але немає готового результату, сумісного предмета для переплавлення або палива.";
        }
        return "Пічка обслужена: забрав " + taken + " предметів, завантажив "
                + inputAdded + " предметів для переплавлення та додав " + fuelAdded + " одиниць палива.";
    }

    private static RecipeType<? extends AbstractCookingRecipe> getCookingRecipeType(
            AbstractFurnaceBlockEntity furnace) {
        if (furnace instanceof BlastFurnaceBlockEntity) return RecipeType.BLASTING;
        if (furnace instanceof SmokerBlockEntity) return RecipeType.SMOKING;
        return RecipeType.SMELTING;
    }

    private static ItemStack getCookingResult(AbstractFurnaceBlockEntity furnace,
                                               ServerLevel level,
                                               ItemStack inputStack) {
        SingleRecipeInput input = new SingleRecipeInput(inputStack.copy());
        var recipe = level.recipeAccess().getRecipeFor(
                getCookingRecipeType(furnace), input, level);
        return recipe.isPresent()
                ? recipe.get().value().assemble(input, level.registryAccess())
                : ItemStack.EMPTY;
    }

    private static boolean canFitFurnaceOutput(AbstractFurnaceBlockEntity furnace,
                                               ItemStack result) {
        if (result.isEmpty()) return false;
        ItemStack output = furnace.getItem(2);
        int maxStackSize = Math.min(result.getMaxStackSize(), furnace.getMaxStackSize());
        if (output.isEmpty()) return result.getCount() <= maxStackSize;
        if (!ItemStack.isSameItemSameComponents(output, result)) return false;
        maxStackSize = Math.min(maxStackSize, output.getMaxStackSize());
        return output.getCount() + result.getCount() <= maxStackSize;
    }

    /** Harvests the nearest mature CropBlock without requiring a mod-specific dependency. */
    public static String harvestNearestCrop(ServerLevel level, BlockPos origin) {
        int radius = 8;
        BlockPos target = BlockPos.betweenClosedStream(
                        origin.offset(-radius, -2, -radius),
                        origin.offset(radius, 3, radius))
                .filter(pos -> {
                    BlockState state = level.getBlockState(pos);
                    return state.getBlock() instanceof CropBlock crop && crop.isMaxAge(state);
                })
                .min(Comparator.comparingDouble(pos -> pos.distToCenterSqr(
                        origin.getX() + 0.5, origin.getY() + 0.5, origin.getZ() + 0.5)))
                .map(BlockPos::immutable)
                .orElse(null);

        if (target == null) return "Поруч не знайшов стиглих культур типу CropBlock.";
        boolean harvested = level.destroyBlock(target, true);
        return harvested
                ? "Зібрав стиглу культуру. Тепер підберу предмети, що випали."
                : "Не вдалося зібрати культуру.";
    }

    /** Plants the nearest compatible CropBlock seed on empty farmland. */
    public static String plantNearestCrop(SimpleContainer inventory, ServerLevel level, BlockPos origin) {
        ItemStack seedStack = ItemStack.EMPTY;
        CropBlock cropBlock = null;
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            ItemStack candidate = inventory.getItem(slot);
            if (candidate.isEmpty() || !(candidate.getItem() instanceof BlockItem blockItem)
                    || !(blockItem.getBlock() instanceof CropBlock crop)) continue;
            seedStack = candidate;
            cropBlock = crop;
            break;
        }

        if (seedStack.isEmpty() || cropBlock == null) {
            return "У моєму інвентарі немає сумісного насіння CropBlock.";
        }

        int radius = 8;
        BlockPos target = BlockPos.betweenClosedStream(
                        origin.offset(-radius, -2, -radius),
                        origin.offset(radius, 2, radius))
                .filter(pos -> level.getBlockState(pos).is(Blocks.FARMLAND)
                        && level.isEmptyBlock(pos.above()))
                .map(BlockPos::immutable)
                .min(Comparator.comparingDouble(pos -> pos.distToCenterSqr(
                        origin.getX() + 0.5, origin.getY() + 0.5, origin.getZ() + 0.5)))
                .orElse(null);

        if (target == null) return "Поруч не знайшов вільної зволоженої або звичайної грядки.";
        BlockPos plantPos = target.above();
        BlockState plantedState = cropBlock.getStateForAge(0);
        if (!plantedState.canSurvive(level, plantPos)) {
            return "Це насіння не може рости на знайденій грядці.";
        }
        if (!level.setBlock(plantPos, plantedState, 3)) {
            return "Не вдалося посадити культуру.";
        }

        seedStack.shrink(1);
        inventory.setChanged();
        return "Посадив " + seedStack.getHoverName().getString() + " на найближчій вільній грядці.";
    }

    /**
     * Stores only surplus: at least one item from every stack stays with Blocky.
     * Works with vanilla and modded containers implementing Container.
     */
    public static String storeExcessInNearestContainer(SimpleContainer inventory,
                                                       ServerLevel level,
                                                       BlockPos origin) {
        BlockEntity target = BlockPos.betweenClosedStream(
                        origin.offset(-SEARCH_RADIUS, -2, -SEARCH_RADIUS),
                        origin.offset(SEARCH_RADIUS, 2, SEARCH_RADIUS))
                .map(level::getBlockEntity)
                .filter(entity -> entity instanceof Container
                        && !(entity instanceof AbstractFurnaceBlockEntity))
                .min(Comparator.comparingDouble(entity ->
                        entity.getBlockPos().distToCenterSqr(origin.getX() + 0.5,
                                origin.getY() + 0.5, origin.getZ() + 0.5)))
                .orElse(null);

        if (target == null) return "Поруч не знайшов сумісну скриню, бочку або модовий контейнер.";

        Container container = (Container) target;
        int moved = 0;
        for (int sourceSlot = 0; sourceSlot < inventory.getContainerSize(); sourceSlot++) {
            ItemStack stack = inventory.getItem(sourceSlot);
            if (stack.isEmpty() || stack.getCount() <= 1) continue;

            // Keep one unit in Blocky's inventory; store only the surplus.
            int surplus = stack.getCount() - 1;
            for (int destinationSlot = 0;
                 destinationSlot < container.getContainerSize() && surplus > 0;
                 destinationSlot++) {
                moved += insertAmount(inventory, sourceSlot, container, destinationSlot, surplus);
                ItemStack updated = inventory.getItem(sourceSlot);
                surplus = updated.isEmpty() ? 0 : updated.getCount() - 1;
            }
        }

        container.setChanged();
        return moved == 0
                ? "Знайшов контейнер, але зайвих предметів для безпечного зберігання немає."
                : "Зберіг у контейнері " + moved + " зайвих предметів; по одному залишив у своєму інвентарі.";
    }

    /** Backwards-compatible entry point; no longer empties containers blindly. */
    public static String interactWithNearestContainer(SimpleContainer inventory,
                                                       ServerLevel level,
                                                       BlockPos origin) {
        return storeExcessInNearestContainer(inventory, level, origin);
    }

    private static int insertIntoSlot(SimpleContainer source, int sourceSlot,
                                      Container destination, int destinationSlot) {
        ItemStack stack = source.getItem(sourceSlot);
        return insertAmount(source, sourceSlot, destination, destinationSlot, stack.getCount());
    }

    private static int insertAmount(SimpleContainer source, int sourceSlot,
                                    Container destination, int destinationSlot, int requested) {
        ItemStack sourceStack = source.getItem(sourceSlot);
        if (sourceStack.isEmpty() || requested <= 0
                || !destination.canPlaceItem(destinationSlot, sourceStack)) return 0;

        ItemStack targetStack = destination.getItem(destinationSlot);
        if (!targetStack.isEmpty()
                && !ItemStack.isSameItemSameComponents(targetStack, sourceStack)) return 0;

        int capacity = targetStack.isEmpty()
                ? Math.min(sourceStack.getMaxStackSize(), destination.getMaxStackSize())
                : Math.min(targetStack.getMaxStackSize(), destination.getMaxStackSize()) - targetStack.getCount();
        int amount = Math.min(Math.min(sourceStack.getCount(), requested), Math.max(0, capacity));
        if (amount <= 0) return 0;

        if (targetStack.isEmpty()) {
            ItemStack inserted = sourceStack.copy();
            inserted.setCount(amount);
            destination.setItem(destinationSlot, inserted);
        } else {
            targetStack.grow(amount);
            destination.setItem(destinationSlot, targetStack);
        }

        sourceStack.shrink(amount);
        if (sourceStack.isEmpty()) source.setItem(sourceSlot, ItemStack.EMPTY);
        source.setChanged();
        destination.setChanged();
        return amount;
    }

    private static int moveSlotToInventory(Container source, int sourceSlot,
                                           SimpleContainer inventory) {
        ItemStack stack = source.getItem(sourceSlot);
        if (stack.isEmpty()) return 0;
        int before = stack.getCount();
        ItemStack remainder = inventory.addItem(stack.copy());
        int moved = before - remainder.getCount();
        if (moved > 0) {
            stack.shrink(moved);
            if (stack.isEmpty()) source.setItem(sourceSlot, ItemStack.EMPTY);
            source.setChanged();
            inventory.setChanged();
        }
        return moved;
    }
}
