package mezz.jei.library.transfer;

import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.common.Internal;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.helpers.IStackHelper;
import mezz.jei.api.recipe.transfer.IRecipeTransferContext;
import mezz.jei.api.recipe.transfer.IRecipeTransferError;
import mezz.jei.api.recipe.transfer.IRecipeTransferHandlerHelper;
import mezz.jei.api.recipe.transfer.RecipeTransferResult;
import mezz.jei.api.recipe.types.IRecipeType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import org.jspecify.annotations.Nullable;

import java.util.List;

/** Bounded vanilla inventory actions; no JEI packets or changes to server capability/permission flags. */
public final class ClientCraftingTransfer {
	private static boolean enabled;
	@Nullable
	private static Pending pending;
	private static final int CLICK_INTERVAL = 2;
	private static final long DEADLINE_NANOS = 60_000_000_000L;
	private static final long CLICK_INTERVAL_NANOS = 100_000_000L;
	private static final long SETTLE_NANOS = 1_000_000_000L;
	public static void enableFabric() { enabled = true; }
	public static boolean isRunning() { return pending != null; }
	public static boolean supports(AbstractContainerMenu menu, IRecipeType<?> type) {
		return enabled && RecipeTypes.CRAFTING.equals(type) &&
			(menu.getClass() == CraftingMenu.class || menu.getClass() == InventoryMenu.class);
	}
	@Nullable
	public static IRecipeTransferError transfer(AbstractContainerMenu menu, Player player,
		List<Slot> crafting, List<Slot> inventory, IStackHelper stackHelper,
		List<IRecipeSlotView> inputs, IRecipeTransferHandlerHelper errors,
		boolean maximum, boolean doTransfer, @Nullable IRecipeTransferContext<?, ?> context) {
		if (!validVanillaLayout(menu, crafting, inventory)) {
			return errors.createUserErrorWithTooltip(Component.literal("This menu does not have the standard vanilla crafting layout."));
		}
		if (pending != null)
			return errors.createUserErrorWithTooltip(Component.literal("A client crafting transfer is already in progress."));
		if (menu != player.containerMenu || !menu.getCarried().isEmpty()) {
			return errors.createUserErrorWithTooltip(Component.literal("Empty your cursor before transferring ingredients."));
		}
		try {
			ClientCraftingPlan.Plan plan = ClientCraftingPlan.create(crafting, inventory,
				slot -> slot.mayPickup(player), stackHelper, inputs, maximum);
			if (doTransfer) {
				AbstractContainerScreen<?> source;
				if (context == null)
					source = visibleContainer(Minecraft.getInstance());
				else
					source = context.getScreen();
				if (source == null || source.getMenu() != menu) {
					return errors.createUserErrorWithTooltip(Component.literal("Open the crafting inventory before transferring ingredients."));
				}
				pending = new Pending(menu, player, plan, context, source);
			}
			return null;
		} catch (ClientCraftingPlan.CannotPlan e) {
			return errors.createUserErrorWithTooltip(Component.literal(e.getMessage()));
		}
	}
	public static boolean validVanillaLayout(AbstractContainerMenu menu, List<Slot> crafting, List<Slot> inventory) {
		int size, start;
		if (menu.getClass() == CraftingMenu.class) {
			size = 9;
			start = 10;
		} else if (menu.getClass() == InventoryMenu.class) {
			size = 4;
			start = 9;
		} else
			return false;
		if (crafting.size() != size || inventory.size() != 36)
			return false;
		for (int i = 0; i < size; i++) {
			Slot slot = crafting.get(i);
			if (slot.index != i + 1 || menu.getSlot(slot.index) != slot)
				return false;
		}
		for (int i = 0; i < 36; i++) {
			Slot slot = inventory.get(i);
			if (slot.index != start + i || menu.getSlot(slot.index) != slot)
				return false;
		}
		return true;
	}
	public static void cancel() {
		Pending old = pending;
		pending = null;
		if (old != null && old.context != null)
			old.context.completeRecipeTransfer(RecipeTransferResult.REJECTED);
	}
	public static void tick(Minecraft client) {
		Pending work = pending;
		if (work == null)
			return;
		long now = System.nanoTime();
		if (now - work.started > DEADLINE_NANOS || client.player != work.player || client.gameMode == null ||
			client.player.containerMenu != work.menu || visibleContainer(client) != work.screen
		) {
			reject(client);
			return;
		}
		if (work.delay-- > 0 || now < work.nextClick)
			return;
		if (work.index == work.plan.clicks().size()) {
			if (!work.plan.result().matches(work.menu)) {
				reject(client);
				return;
			}
			if (work.settledAt == 0)
				work.settledAt = now;
			if (now - work.settledAt < SETTLE_NANOS)
				return; // Predictions may be corrected; not a packet acknowledgement.
			pending = null;
			if (work.context != null)
				work.context.completeRecipeTransfer(RecipeTransferResult.SUCCESS);
			return;
		}
		var click = work.plan.clicks().get(work.index);
		if (!click.before().matches(work.menu)) {
			reject(client);
			return;
		}
		Slot slot = work.menu.getSlot(click.slot());
		boolean allowed;
		if (work.menu.getCarried().isEmpty())
			allowed = slot.mayPickup(work.player);
		else
			allowed = slot.mayPlace(work.menu.getCarried());
		if (!allowed) {
			reject(client);
			return;
		}
		try {
			client.gameMode.handleContainerInput(work.menu.containerId, click.slot(), click.button(), ContainerInput.PICKUP, client.player);
		} catch (RuntimeException error) {
			reject(client);
			return;
		}
		work.index++;
		work.delay = CLICK_INTERVAL - 1;
		work.nextClick = now + CLICK_INTERVAL_NANOS;
	}
	@Nullable
	private static AbstractContainerScreen<?> visibleContainer(Minecraft client) {
		if (client.gui.screen() instanceof AbstractContainerScreen<?> screen)
			return screen;
		return Internal.getOptionalJeiRuntime().flatMap(runtime -> {
				var recipes = runtime.getGuiRuntime().getRecipesGui();
				if (!recipes.isOpen())
					return java.util.Optional.<net.minecraft.client.gui.screens.Screen>empty();
				return recipes.getParentScreen();
			})
			.filter(AbstractContainerScreen.class::isInstance).map(screen -> (AbstractContainerScreen<?>) screen).orElse(null);
	}
	private static void reject(Minecraft client) {
		cancel();
		if (client.player != null)
			client.player.sendSystemMessage(Component.literal(
				"JEI stopped the client transfer because the window or inventory changed. No drop actions were sent. Check your cursor and inventory before retrying."));
	}
	private static final class Pending {
		final AbstractContainerMenu menu;
		final Player player;
		final ClientCraftingPlan.Plan plan;
		@Nullable
		final IRecipeTransferContext<?, ?> context;
		final AbstractContainerScreen<?> screen;
		int index, delay;
		final long started = System.nanoTime();
		long nextClick, settledAt;
		Pending(AbstractContainerMenu menu, Player player, ClientCraftingPlan.Plan plan, @Nullable IRecipeTransferContext<?, ?> context, AbstractContainerScreen<?> screen) {
			this.menu = menu;
			this.player = player;
			this.plan = plan;
			this.context = context;
			this.screen = screen;
		}
	}
	private ClientCraftingTransfer() {}
}
