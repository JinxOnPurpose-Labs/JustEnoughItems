package mezz.jei.fabric.test;

import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.common.Internal;
import mezz.jei.common.transfer.RecipeTransferService;
import mezz.jei.gui.recipes.RecipeTransferButtonController;
import mezz.jei.gui.recipes.RecipesGui;
import mezz.jei.library.transfer.ClientCraftingTransfer;
import mezz.jei.test.lib.JUnitXmlTestReporter;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.Minecraft;
import java.util.function.Consumer;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** Real networking against an owned disposable localhost vanilla server, not a server-JEI mock. */
@SuppressWarnings("UnstableApiUsage")
public class ClientOnlyCraftingClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		JUnitXmlTestReporter.runAndReport("fabric-client-gametest", getClass().getSimpleName(), () -> {
			try (ExternalTestServer server = ExternalTestServer.startVanillaWithDialogDatapack(context);
				ExternalTestServer.Connection ignored = server.connect()
			) {
				JeiFabricClientGameTestAssertions.assertJeiStartedWithFallbackRecipes(context);
				JeiFabricClientGameTestAssertions.assertVanillaServer(context);
				server.commandReport("gamemode survival @a");
				playerGrid(context, server, false);
				playerGrid(context, server, true);
				table(context, server, false);
				table(context, server, true);
				nineWayMaximum(context, server);
				manualCraftImmediatelyAfterBatch(context, server);
				apiRecipeViewStaysBound(context, server);
				cancelBeforeTick(context, server);
				changedInventoryBeforeTick(context, server);
				JeiFabricClientGameTestAssertions.assertVanillaServer(context);
			}
			JeiFabricClientGameTestAssertions.assertClientRecipesCleared(context, "client-only vanilla transfer server");
		});
	}
	private static void check(boolean ok, String message) {
		if (!ok)
			throw new AssertionError(message);
	}
	private static int inventoryCount(net.minecraft.client.Minecraft client, Item item) {
		int count = 0;
		for (int i = 0; i < client.player.getInventory().getContainerSize(); i++) {
			ItemStack stack = client.player.getInventory().getItem(i);
			if (stack.is(item))
				count += stack.getCount();
		}
		return count;
	}
	private static int gridCount(AbstractContainerMenu menu, Item item, int size) {
		int count = 0;
		for (int i = 1; i <= size; i++)
			if (menu.getSlot(i).getItem().is(item))
				count += menu.getSlot(i).getItem().getCount();
		return count;
	}
	private static void closeScreens(ClientGameTestContext ctx) {
		ctx.runOnClient(client -> {
			for (int i = 0; i < 3 && client.gui.screen() != null; i++)
				client.gui.screen().onClose();
		});
		for (int i = 0; i < 8; i++)
			ctx.waitTick();
	}
	private static void seed(ClientGameTestContext ctx, ExternalTestServer server, Item item, String id) {
		seed(ctx, server, item, id, 16);
	}
	private static void seed(ClientGameTestContext ctx, ExternalTestServer server, Item item, String id, int count) {
		closeScreens(ctx);
		server.commandReport("clear @a");
		server.commandReport("give @a " + id + " " + count);
		JeiFabricClientGameTestAssertions.waitForAsync(ctx, client -> inventoryCount(client, item) == count,
			"Server did not synchronize seeded synthetic ingredients");
	}
	private static IRecipeLayoutDrawable<?> layout(net.minecraft.client.Minecraft client, Item output, Item input) {
		var runtime = Internal.getOptionalJeiRuntime().orElseThrow();
		var gui = runtime.getGuiRuntime().getRecipesGui();
		var focus = runtime.getJeiHelpers().getFocusFactory().createFocus(RecipeIngredientRole.OUTPUT, VanillaTypes.ITEM_STACK, new ItemStack(output));
		gui.show(focus);
		check(gui.setRecipeCategory(RecipeTypes.CRAFTING), "Crafting category unavailable on vanilla connection");
		return gui.getVisibleRecipeLayouts().stream()
			.filter(l -> l.getRecipeSlotsView().getSlotViews(RecipeIngredientRole.OUTPUT).stream().flatMap(IRecipeSlotView::getItemStacks).anyMatch(s -> s.is(output)))
			.filter(l -> l.getRecipeSlotsView().getSlotViews(RecipeIngredientRole.INPUT).stream().flatMap(IRecipeSlotView::getItemStacks).anyMatch(s -> s.is(input)))
			.findFirst().orElseThrow(() -> new AssertionError("Expected visible vanilla crafting recipe"));
	}
	private static void request(ClientGameTestContext ctx, Item output, Item input, boolean maximum, int gridSize) {
		queue(ctx, output, input, maximum, gridSize, true, client -> {
			check(ClientCraftingTransfer.isRunning(), "Transfer must be queued before its first tick");
			ClientCraftingTransfer.tick(client);
			check(!ClientCraftingTransfer.isRunning(), "A single client tick must finish the entire batch without pacing/settling delays");
			check(gridCount(client.player.containerMenu, input, gridSize) > 0 && client.player.containerMenu.getCarried().isEmpty(), "One-tick batch did not finish locally with empty cursor");
		});
	}
	private static void queue(ClientGameTestContext ctx, Item output, Item input, boolean maximum, int gridSize, Consumer<Minecraft> afterQueue) {
		queue(ctx, output, input, maximum, gridSize, false, afterQueue);
	}
	private static void queue(ClientGameTestContext ctx, Item output, Item input, boolean maximum, int gridSize, boolean buttonPath, Consumer<Minecraft> afterQueue) {
		ctx.runOnClient(client -> {
			check(!Internal.getServerConnection().isJeiOnServer(), "Server JEI must remain absent");
			var recipe = layout(client, output, input);
			var runtime = Internal.getOptionalJeiRuntime().orElseThrow();
			var gui = runtime.getGuiRuntime().getRecipesGui();
			var parent = (AbstractContainerScreen<?>) gui.getParentScreen().orElseThrow();
			int before = inventoryCount(client, input);
			check(runtime.getRecipeTransferManager().transferRecipe(parent, recipe, client.player, maximum, false).isEmpty(), "Client-only transfer preview should be available");
			check(inventoryCount(client, input) == before && gridCount(parent.getMenu(), input, gridSize) == 0 && parent.getMenu().getCarried().isEmpty() && !ClientCraftingTransfer.isRunning(), "Preview mutated inventory/cursor/queue");
			if (buttonPath) {
				var button = new RecipeTransferButtonController(recipe, (RecipesGui) gui, new RecipeTransferService(runtime.getRecipeTransferManager()));
				check(button.updateRecipeTransferError() == null, "Actual JEI transfer button should be available");
				check(button.transferRecipe(maximum, false), "Actual transfer button request rejected");
				check(!gui.isOpen() && client.gui.screen() == parent, "Actual button must restore the original container before the batch tick");
			} else {
				check(runtime.getRecipeTransferManager().transferRecipe(parent, recipe, client.player, maximum, true).isEmpty(), "Client-only transfer request rejected");
				check(gui.isOpen(), "API transfer unexpectedly closed the recipe view");
			}
			afterQueue.accept(client);
		});
	}
	private static void playerGrid(ClientGameTestContext ctx, ExternalTestServer server, boolean max) {
		seed(ctx, server, Items.OAK_LOG, "minecraft:oak_log");
		ctx.runOnClient(client -> client.gui.setScreen(new InventoryScreen(client.player)));
		request(ctx, Items.OAK_PLANKS, Items.OAK_LOG, max, 4);
		int expected;
		if (max)
			expected = 16;
		else
			expected = 1;
		JeiFabricClientGameTestAssertions.waitForAsync(ctx, client -> !ClientCraftingTransfer.isRunning() &&
			gridCount(client.player.inventoryMenu, Items.OAK_LOG, 4) == expected && inventoryCount(client, Items.OAK_LOG) == 16 - expected &&
			client.player.inventoryMenu.getCarried().isEmpty() && client.player.inventoryMenu.getSlot(0).getItem().is(Items.OAK_PLANKS),
			"Client-only player-grid transfer did not settle with server-derived crafting result");
		assertServerInventory(ctx, server, "minecraft:oak_log", 16 - expected);
	}
	private static void table(ClientGameTestContext ctx, ExternalTestServer server, boolean max) {
		seed(ctx, server, Items.OAK_PLANKS, "minecraft:oak_planks");
		openTable(ctx, server);
		request(ctx, Items.CRAFTING_TABLE, Items.OAK_PLANKS, max, 9);
		int expected;
		if (max)
			expected = 16;
		else
			expected = 4;
		JeiFabricClientGameTestAssertions.waitForAsync(ctx, client -> !ClientCraftingTransfer.isRunning() &&
			gridCount(client.player.containerMenu, Items.OAK_PLANKS, 9) == expected && inventoryCount(client, Items.OAK_PLANKS) == 16 - expected &&
			client.player.containerMenu.getCarried().isEmpty() && client.player.containerMenu.getSlot(0).getItem().is(Items.CRAFTING_TABLE),
			"Client-only crafting-table transfer did not settle with server-derived result");
		assertServerInventory(ctx, server, "minecraft:oak_planks", 16 - expected);
	}
	private static void openTable(ClientGameTestContext ctx, ExternalTestServer server) {
		BlockPos pos = ctx.computeOnClient(client -> client.player.blockPosition().offset(1, 0, 0));
		server.commandReport("setblock " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " minecraft:crafting_table");
		JeiFabricClientGameTestAssertions.waitForAsync(ctx, client -> client.level.getBlockState(pos).is(Blocks.CRAFTING_TABLE), "Synthetic crafting table did not synchronize");
		ctx.runOnClient(client -> client.gameMode.useItemOn(client.player, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false)));
		JeiFabricClientGameTestAssertions.waitForAsync(ctx, client -> client.gui.screen() instanceof CraftingScreen && client.player.containerMenu.getClass() == CraftingMenu.class, "Vanilla server did not open crafting table");
	}
	private static void nineWayMaximum(ClientGameTestContext ctx, ExternalTestServer server) {
		seed(ctx, server, Items.WHEAT, "minecraft:wheat", 512);
		openTable(ctx, server);
		request(ctx, Items.HAY_BLOCK, Items.WHEAT, true, 9);
		JeiFabricClientGameTestAssertions.waitForAsync(ctx, client -> gridCount(client.player.containerMenu, Items.WHEAT, 9) == 504 && inventoryCount(client, Items.WHEAT) == 8 &&
			client.player.containerMenu.getCarried().isEmpty() && client.player.containerMenu.getSlot(0).getItem().is(Items.HAY_BLOCK),
			"Nine-way max batch did not reconcile with vanilla server result");
		assertServerInventory(ctx, server, "minecraft:wheat", 8);
	}
	private static void manualCraftImmediatelyAfterBatch(ClientGameTestContext ctx, ExternalTestServer server) {
		seed(ctx, server, Items.OAK_LOG, "minecraft:oak_log");
		ctx.runOnClient(client -> client.gui.setScreen(new InventoryScreen(client.player)));
		request(ctx, Items.OAK_PLANKS, Items.OAK_LOG, false, 4);
		JeiFabricClientGameTestAssertions.waitForAsync(ctx, client -> client.player.inventoryMenu.getSlot(0).getItem().is(Items.OAK_PLANKS), "Vanilla server crafting result unavailable");
		ctx.runOnClient(client -> {
			check(!ClientCraftingTransfer.isRunning(), "Completed dispatch must not keep a stale settling guard alive");
			var gui = Internal.getOptionalJeiRuntime().orElseThrow().getGuiRuntime().getRecipesGui();
			if (gui.isOpen())
				client.gui.screen().onClose();
			check(client.gui.screen() instanceof InventoryScreen, "Return to real crafting inventory before simulated user action");
			var menu = client.player.inventoryMenu;
			check(menu.getSlot(9).getItem().isEmpty(), "Synthetic output destination must be empty");
			// Test-only USER result-taking actions, never part of the production fallback plan.
			client.gameMode.handleContainerInput(menu.containerId, 0, 0, net.minecraft.world.inventory.ContainerInput.PICKUP, client.player);
			client.gameMode.handleContainerInput(menu.containerId, 9, 0, net.minecraft.world.inventory.ContainerInput.PICKUP, client.player);
			ClientCraftingTransfer.tick(client);
			check(!ClientCraftingTransfer.isRunning() && menu.getCarried().isEmpty(), "Manual crafting after dispatch must not reactivate a transfer/settling guard");
		});
		JeiFabricClientGameTestAssertions.waitForAsync(ctx, client -> inventoryCount(client, Items.OAK_PLANKS) == 4 && gridCount(client.player.inventoryMenu, Items.OAK_LOG, 4) == 0, "Immediate manual craft did not reconcile");
		assertServerInventory(ctx, server, "minecraft:oak_log", 15);
		assertServerInventory(ctx, server, "minecraft:oak_planks", 4);
	}
	private static void apiRecipeViewStaysBound(ClientGameTestContext ctx, ExternalTestServer server) {
		seed(ctx, server, Items.OAK_LOG, "minecraft:oak_log");
		ctx.runOnClient(client -> client.gui.setScreen(new InventoryScreen(client.player)));
		queue(ctx, Items.OAK_PLANKS, Items.OAK_LOG, false, 4, client -> {
			ClientCraftingTransfer.tick(client);
			check(!ClientCraftingTransfer.isRunning() && gridCount(client.player.inventoryMenu, Items.OAK_LOG, 4) == 1 &&
				client.player.inventoryMenu.getCarried().isEmpty(), "API-open recipe view must dispatch fully in one tick too");
		});
		assertServerInventory(ctx, server, "minecraft:oak_log", 15);
	}
	private static void cancelBeforeTick(ClientGameTestContext ctx, ExternalTestServer server) {
		seed(ctx, server, Items.OAK_LOG, "minecraft:oak_log");
		ctx.runOnClient(client -> client.gui.setScreen(new InventoryScreen(client.player)));
		queue(ctx, Items.OAK_PLANKS, Items.OAK_LOG, false, 4, client -> {
			check(ClientCraftingTransfer.isRunning(), "Cancellation precondition requires queued transfer");
			client.gui.setScreen(null);
			ClientCraftingTransfer.tick(client);
			check(!ClientCraftingTransfer.isRunning() && gridCount(client.player.inventoryMenu, Items.OAK_LOG, 4) == 0 &&
				inventoryCount(client, Items.OAK_LOG) == 16 && client.player.inventoryMenu.getCarried().isEmpty(), "Closed window must cancel before the first action");
		});
		assertServerInventory(ctx, server, "minecraft:oak_log", 16);
	}
	private static void changedInventoryBeforeTick(ClientGameTestContext ctx, ExternalTestServer server) {
		seed(ctx, server, Items.OAK_LOG, "minecraft:oak_log");
		ctx.runOnClient(client -> client.gui.setScreen(new InventoryScreen(client.player)));
		queue(ctx, Items.OAK_PLANKS, Items.OAK_LOG, false, 4, client -> {
			check(ClientCraftingTransfer.isRunning(), "Snapshot fence precondition requires queued transfer");
			var slot = client.player.inventoryMenu.getSlot(1);
			ItemStack original = slot.getItem().copy();
			try {
				// Synthetic client-only mismatch, restored below; never submitted as a click to the server.
				slot.set(new ItemStack(Items.PAPER));
				ClientCraftingTransfer.tick(client);
				check(!ClientCraftingTransfer.isRunning() && slot.getItem().is(Items.PAPER) &&
					inventoryCount(client, Items.OAK_LOG) == 16 && client.player.inventoryMenu.getCarried().isEmpty(), "Stale snapshot must abort before sending any action");
			} finally {
				slot.set(original);
			}
		});
		assertServerInventory(ctx, server, "minecraft:oak_log", 16);
	}
	private static void assertServerInventory(ClientGameTestContext ctx, ExternalTestServer server, String id, int expected) {
		// No production wait/ack fiction: the test independently polls authoritative server state.
		for (int attempt = 0; attempt < 60; attempt++) {
			String report = server.commandReport("data get entity @a[limit=1] Inventory");
			String cursor = server.commandReport("execute as @a unless items entity @s player.cursor * run say JEI_TEST_EMPTY_CURSOR");
			if (serverInventoryCount(report, id) == expected && cursor.contains("JEI_TEST_EMPTY_CURSOR"))
				return;
			for (int i = 0; i < 3; i++)
				ctx.waitTick();
		}
		throw new AssertionError("Actual vanilla server inventory/cursor did not reconcile with planned transfer");
	}
	private static int serverInventoryCount(String report, String id) {
		String marker = "following entity data: ";
		int start = report.indexOf(marker);
		check(start >= 0, "Vanilla server inventory report missing");
		String snbt = report.substring(start + marker.length()).lines().findFirst().orElseThrow().trim();
		try {
			CompoundTag root = TagParser.parseCompoundFully("{Items:" + snbt + "}");
			int count = 0;
			for (Tag entry : root.getListOrEmpty("Items")) {
				if (entry instanceof CompoundTag stack && stack.getStringOr("id", "").equals(id))
					count += stack.getIntOr("count", 0);
			}
			return count;
		} catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
			throw new AssertionError("Could not parse synthetic server inventory report", e);
		}
	}
}
