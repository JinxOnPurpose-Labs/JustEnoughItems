package mezz.jei.library.transfer;

import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.helpers.IStackHelper;
import mezz.jei.common.transfer.RecipeTransferUtil;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** Pure copy-on-write click planning. Never mutates the live menu, cursor or inventory. */
public final class ClientCraftingPlan {
	public static final int MAX_CLICKS = 256;
	public record Snapshot(Map<Integer, ItemStack> slots, ItemStack cursor) {
		public boolean matches(AbstractContainerMenu menu) {
			if (!ItemStack.matches(cursor, menu.getCarried()))
				return false;
			for (var entry : slots.entrySet()) {
				if (!ItemStack.matches(entry.getValue(), menu.getSlot(entry.getKey()).getItem()))
					return false;
			}
			return true;
		}
	}
	public record Click(int slot, int button, Snapshot before) {}
	public record Plan(List<Click> clicks, Snapshot result, int sets) {}
	public static final class CannotPlan extends RuntimeException {
		public CannotPlan(String reason) { super(reason); }
	}
	private final Map<Integer, Slot> definitions = new LinkedHashMap<>();
	private final Map<Integer, ItemStack> slots = new LinkedHashMap<>();
	private final List<Click> clicks = new ArrayList<>();
	private final Predicate<Slot> canPickup;
	private ItemStack cursor = ItemStack.EMPTY;

	private ClientCraftingPlan(List<Slot> crafting, List<Slot> inventory, Predicate<Slot> canPickup) {
		this.canPickup = canPickup;
		for (List<Slot> group : List.of(crafting, inventory)) {
			for (Slot slot : group) {
				if (slot.index <= 0 || slot.isFake() || definitions.putIfAbsent(slot.index, slot) != null) {
					throw new CannotPlan("Unsafe or overlapping transfer slots.");
				}
				slots.put(slot.index, slot.getItem().copy());
			}
		}
	}
	private Snapshot snapshot() { return new Snapshot(Map.copyOf(slots), cursor); }
	private static ItemStack count(ItemStack stack, int count) {
		if (count <= 0)
			return ItemStack.EMPTY;
		return stack.copyWithCount(count);
	}
	private static boolean same(ItemStack a, ItemStack b) { return !a.isEmpty() && !b.isEmpty() && ItemStack.isSameItemSameComponents(a, b); }
	private int room(int id, ItemStack stack) {
		Slot slot = definitions.get(id);
		ItemStack existing = slots.get(id);
		if (!slot.mayPlace(stack) || (!existing.isEmpty() && !same(existing, stack)))
			return 0;
		return Math.max(0, Math.min(stack.getMaxStackSize(), slot.getMaxStackSize(stack)) - existing.getCount());
	}
	private void click(int id, int button) {
		if (clicks.size() >= MAX_CLICKS)
			throw new CannotPlan("This transfer needs too many inventory clicks.");
		Slot slot = definitions.get(id);
		if (slot == null || id <= 0 || (button != 0 && button != 1))
			throw new CannotPlan("Unsafe click.");
		Snapshot before = snapshot();
		ItemStack existing = slots.get(id);
		if (cursor.isEmpty()) {
			if (existing.isEmpty() || !canPickup.test(slot))
				throw new CannotPlan("Cannot pick up an ingredient.");
			int taken = existing.getCount();
			if (button != 0)
				taken = (existing.getCount() + 1) / 2;
			cursor = count(existing, taken);
			slots.put(id, count(existing, existing.getCount() - taken));
		} else {
			int amount = Math.min(cursor.getCount(), room(id, cursor));
			if (button == 1)
				amount = Math.min(1, amount);
			if (amount <= 0)
				throw new CannotPlan("No room for an ingredient.");
			slots.put(id, count(cursor, existing.getCount() + amount));
			cursor = count(cursor, cursor.getCount() - amount);
		}
		clicks.add(new Click(id, button, before));
	}
	private void returnCursor(List<Slot> inventory) {
		// Merge before taking an empty slot. No outside clicks, swaps, quick-move or drops.
		for (int pass = 0; pass < 2 && !cursor.isEmpty(); pass++) {
			for (Slot slot : inventory) {
				if (cursor.isEmpty())
					break;
				ItemStack existing = slots.get(slot.index);
				boolean candidate = existing.isEmpty();
				if (pass == 0)
					candidate = same(existing, cursor);
				if (candidate && room(slot.index, cursor) > 0)
					click(slot.index, 0);
			}
		}
		if (!cursor.isEmpty())
			throw new CannotPlan("Make room in your inventory to clear the crafting grid first.");
	}
	public static Plan create(List<Slot> crafting, List<Slot> inventory, Predicate<Slot> canPickup,
		IStackHelper helper, List<IRecipeSlotView> inputs, boolean maximum) {
		ClientCraftingPlan model = new ClientCraftingPlan(crafting, inventory, canPickup);
		for (Slot slot : crafting) {
			if (!model.slots.get(slot.index).isEmpty()) {
				model.click(slot.index, 0);
				model.returnCursor(inventory);
			}
		}
		Map<Slot, ItemStack> available = new LinkedHashMap<>();
		for (Slot slot : inventory)
			available.put(slot, model.slots.get(slot.index));
		var allocation = RecipeTransferUtil.getRecipeTransferOperations(helper, available, inputs, crafting);
		if (!allocation.missingItems.isEmpty())
			throw new CannotPlan("Missing ingredients for this recipe.");
		Map<Integer, ItemStack> demands = new LinkedHashMap<>();
		for (var operation : allocation.results) {
			if (operation.count() != 1 || demands.containsKey(operation.craftingSlotId())) {
				throw new CannotPlan("Client transfer supports ordinary vanilla crafting ingredients only.");
			}
			ItemStack source = model.slots.get(operation.inventorySlotId());
			if (source == null || source.isEmpty())
				throw new CannotPlan("Ingredient allocation changed.");
			demands.put(operation.craftingSlotId(), source.copyWithCount(1));
		}
		if (demands.isEmpty())
			throw new CannotPlan("This recipe has no transferable ingredients.");
		int sets = 1;
		if (maximum) {
			sets = Integer.MAX_VALUE;
			for (var demand : demands.entrySet()) {
				ItemStack type = demand.getValue();
				int perSet = (int) demands.values().stream().filter(other -> same(type, other)).count();
				int total = inventory.stream().mapToInt(slot -> {
						ItemStack stack = model.slots.get(slot.index);
						if (same(stack, type))
							return stack.getCount();
						return 0;
					})
					.sum();
				sets = Math.min(sets, total / perSet);
				sets = Math.min(sets, model.room(demand.getKey(), type));
			}
		}
		if (sets < 1)
			throw new CannotPlan("Not enough room or ingredients.");
		for (var demand : demands.entrySet()) {
			int target = demand.getKey(), needed = sets;
			if (!model.definitions.containsKey(target))
				throw new CannotPlan("Unsafe destination.");
			for (Slot source : inventory) {
				if (needed == 0)
					break;
				while (needed > 0 && same(model.slots.get(source.index), demand.getValue())) {
					ItemStack stack = model.slots.get(source.index);
					int half = (stack.getCount() + 1) / 2;
					int button = 0;
					if (stack.getCount() > needed && half <= needed)
						button = 1;
					model.click(source.index, button);
					int amount = Math.min(needed, model.cursor.getCount());
					if (amount == model.cursor.getCount())
						model.click(target, 0);
					else
						for (int i = 0; i < amount; i++)
							model.click(target, 1);
					needed -= amount;
					// Return any remainder to its compatible source slot, never outside the window.
					if (!model.cursor.isEmpty())
						model.click(source.index, 0);
				}
			}
			if (needed != 0)
				throw new CannotPlan("Ingredient allocation could not be completed.");
		}
		if (!model.cursor.isEmpty())
			throw new CannotPlan("Transfer would leave a carried item.");
		return new Plan(List.copyOf(model.clicks), model.snapshot(), sets);
	}
}
