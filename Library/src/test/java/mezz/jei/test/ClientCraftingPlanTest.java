package mezz.jei.test;

import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.helpers.IStackHelper;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.common.ingredients.TypedIngredient;
import mezz.jei.library.transfer.ClientCraftingPlan;
import net.minecraft.DetectedVersion;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ClientCraftingPlanTest {
	@BeforeAll
	static void setup() { SharedConstants.setVersion(DetectedVersion.BUILT_IN); Bootstrap.bootStrap(); BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(VanillaRegistries.createWorldLookup()).forEach(DataComponentInitializers.PendingComponents::apply); }
	private static final IStackHelper STACKS = (IStackHelper) Proxy.newProxyInstance(IStackHelper.class.getClassLoader(), new Class<?>[]{IStackHelper.class}, (proxy, method, args) -> {
		if (method.getName().equals("getUidForStack")) {
			Object value = args[0];
			ItemStack stack;
			if (value instanceof ITypedIngredient<?> typed)
				stack = (ItemStack) typed.getIngredient();
			else
				stack = (ItemStack) value;
			return List.of(stack.getItem(), stack.getComponentsPatch());
		}
		throw new AssertionError(method.getName());
	});
	private static IRecipeSlotView input(ItemStack... stacks) {
		List<ITypedIngredient<?>> typed = Arrays.stream(stacks).<ITypedIngredient<?>>map(s -> TypedIngredient.createUnvalidated(VanillaTypes.ITEM_STACK, s)).toList();
		return (IRecipeSlotView) Proxy.newProxyInstance(IRecipeSlotView.class.getClassLoader(), new Class<?>[]{IRecipeSlotView.class}, (proxy, method, args) -> switch (method.getName()) {
			case "isEmpty" -> typed.isEmpty();
			case "getAllIngredientsList" -> typed;
			case "getAllIngredients" -> typed.stream();
			default -> throw new AssertionError(method.getName());
		});
	}
	private static final class Fixture {
		final SimpleContainer data;
		final List<Slot> grid = new ArrayList<>(), inv = new ArrayList<>();
		Fixture(int width) {
			data = new SimpleContainer(width * width + 36);
			for (int i = 0; i < data.getContainerSize(); i++) {
				Slot.Section section = Slot.Section.INVENTORY;
				if (i < width * width)
					section = Slot.Section.INPUT;
				Slot slot = new Slot(data, i, 0, 0, section);
				slot.index = i + 1;
				if (i < width * width)
					grid.add(slot);
				else
					inv.add(slot);
			}
		}
		ClientCraftingPlan.Plan plan(List<IRecipeSlotView> inputs, boolean max) { return ClientCraftingPlan.create(grid, inv, slot -> true, STACKS, inputs, max); }
		Map<Object, Integer> totals() {
			Map<Object, Integer> result = new HashMap<>();
			for (int i = 0; i < data.getContainerSize(); i++)
				add(result, data.getItem(i));
			return result;
		}
		void validate(ClientCraftingPlan.Plan plan, Map<Object, Integer> initial) {
			assertTrue(plan.result().cursor().isEmpty());
			for (var step : plan.clicks()) {
				assertTrue(step.slot() > 0);
				assertTrue(step.button() == 0 || step.button() == 1);
				Map<Object, Integer> counts = new HashMap<>();
				step.before().slots().values().forEach(s -> add(counts, s));
				add(counts, step.before().cursor());
				assertEquals(initial, counts);
			}
			Map<Object, Integer> end = new HashMap<>();
			plan.result().slots().values().forEach(s -> add(end, s));
			add(end, plan.result().cursor());
			assertEquals(initial, end);
			assertTrue(plan.clicks().size() <= ClientCraftingPlan.MAX_CLICKS);
		}
	}
	private static void add(Map<Object, Integer> totals, ItemStack stack) {
		if (!stack.isEmpty())
			totals.merge(List.of(stack.getItem(), stack.getComponentsPatch()), stack.getCount(), Integer::sum);
	}
	@Test
	void previewIsPureAndSingleTransferConservesItems() {
		Fixture f = new Fixture(2);
		f.inv.getFirst().set(new ItemStack(Items.OAK_PLANKS, 16));
		Map<Object, Integer> initial = f.totals();
		var plan = f.plan(List.of(input(new ItemStack(Items.OAK_PLANKS))), false);
		assertEquals(initial, f.totals());
		assertTrue(f.grid.getFirst().getItem().isEmpty());
		assertEquals(16, f.inv.getFirst().getItem().getCount());
		assertEquals(1, plan.result().slots().get(1).getCount());
		assertEquals(15, plan.result().slots().get(5).getCount());
		f.validate(plan, initial);
	}
	@Test
	void repeatedIngredientsAreReservedWithoutDuplication() {
		Fixture f = new Fixture(2);
		f.inv.getFirst().set(new ItemStack(Items.OAK_PLANKS, 3));
		var initial = f.totals();
		var plan = f.plan(List.of(input(new ItemStack(Items.OAK_PLANKS)), input(new ItemStack(Items.OAK_PLANKS))), false);
		assertEquals(1, plan.result().slots().get(1).getCount());
		assertEquals(1, plan.result().slots().get(2).getCount());
		assertEquals(1, plan.result().slots().get(5).getCount());
		f.validate(plan, initial);
	}
	@Test
	void missingRepeatedIngredientFailsBeforeAnyMutation() {
		Fixture f = new Fixture(2);
		f.inv.getFirst().set(new ItemStack(Items.STICK, 1));
		var initial = f.totals();
		assertThrows(ClientCraftingPlan.CannotPlan.class, () -> f.plan(List.of(input(new ItemStack(Items.STICK)), input(new ItemStack(Items.STICK))), false));
		assertEquals(initial, f.totals());
	}
	@Test
	void maximumUsesCompleteSets() {
		Fixture f = new Fixture(2);
		f.inv.getFirst().set(new ItemStack(Items.OAK_PLANKS, 11));
		var initial = f.totals();
		var plan = f.plan(List.of(input(new ItemStack(Items.OAK_PLANKS)), input(new ItemStack(Items.OAK_PLANKS))), true);
		assertEquals(5, plan.sets());
		assertEquals(5, plan.result().slots().get(1).getCount());
		assertEquals(5, plan.result().slots().get(2).getCount());
		f.validate(plan, initial);
	}
	@Test
	void oldGridContentsMergeAndReturnBeforeFilling() {
		Fixture f = new Fixture(2);
		f.grid.getFirst().set(new ItemStack(Items.COBBLESTONE, 32));
		f.inv.getFirst().set(new ItemStack(Items.OAK_PLANKS, 4));
		f.inv.get(1).set(new ItemStack(Items.COBBLESTONE, 48));
		var initial = f.totals();
		var plan = f.plan(List.of(input(new ItemStack(Items.OAK_PLANKS))), false);
		assertTrue(plan.result().slots().get(1).is(Items.OAK_PLANKS));
		assertEquals(64, plan.result().slots().get(6).getCount());
		assertEquals(16, plan.result().slots().get(7).getCount());
		f.validate(plan, initial);
		assertEquals(initial, f.totals());
	}
	@Test
	void fullInventoryRejectsGridClearingWithoutMutation() {
		Fixture f = new Fixture(2);
		f.grid.getFirst().set(new ItemStack(Items.COBBLESTONE));
		f.inv.forEach(s -> s.set(new ItemStack(Items.STONE, 64)));
		var initial = f.totals();
		assertThrows(ClientCraftingPlan.CannotPlan.class, () -> f.plan(List.of(input(new ItemStack(Items.STONE))), false));
		assertEquals(initial, f.totals());
	}
	@Test
	void componentDifferencesAreNotStripped() {
		Fixture f = new Fixture(2);
		ItemStack have = new ItemStack(Items.PAPER);
		have.set(DataComponents.CUSTOM_NAME, Component.literal("Synthetic B"));
		f.inv.getFirst().set(have);
		ItemStack need = new ItemStack(Items.PAPER);
		need.set(DataComponents.CUSTOM_NAME, Component.literal("Synthetic A"));
		var initial = f.totals();
		assertThrows(ClientCraftingPlan.CannotPlan.class, () -> f.plan(List.of(input(need)), false));
		assertEquals(initial, f.totals());
	}
	@Test
	void alternativesSelectAvailableItems() {
		Fixture f = new Fixture(3);
		f.inv.getFirst().set(new ItemStack(Items.BIRCH_PLANKS, 10));
		var initial = f.totals();
		var plan = f.plan(List.of(input(new ItemStack(Items.OAK_PLANKS), new ItemStack(Items.BIRCH_PLANKS))), false);
		assertTrue(plan.result().slots().get(1).is(Items.BIRCH_PLANKS));
		f.validate(plan, initial);
	}
	@Test
	void blockedPickupAndOutputSlotAreRejected() {
		Fixture f = new Fixture(2);
		f.inv.getFirst().set(new ItemStack(Items.STICK, 5));
		assertThrows(ClientCraftingPlan.CannotPlan.class, () -> ClientCraftingPlan.create(f.grid, f.inv, s -> false, STACKS, List.of(input(new ItemStack(Items.STICK))), false));
		f.grid.getFirst().index = 0;
		assertThrows(ClientCraftingPlan.CannotPlan.class, () -> f.plan(List.of(input(new ItemStack(Items.STICK))), false));
	}
	@Test
	void maxNineWaySplitUsesBoundedHalfStackClicks() {
		Fixture f = new Fixture(3);
		for (int i = 0; i < 8; i++)
			f.inv.get(i).set(new ItemStack(Items.COBBLESTONE, 64));
		var initial = f.totals();
		var inputs = new ArrayList<IRecipeSlotView>();
		for (int i = 0; i < 9; i++)
			inputs.add(input(new ItemStack(Items.COBBLESTONE)));
		var plan = f.plan(inputs, true);
		assertEquals(56, plan.sets());
		assertTrue(plan.clicks().size() > 18, "Stress plan must need more than a trivial pick/place per slot");
		for (int i = 1; i <= 9; i++)
			assertEquals(56, plan.result().slots().get(i).getCount());
		f.validate(plan, initial);
	}
}
