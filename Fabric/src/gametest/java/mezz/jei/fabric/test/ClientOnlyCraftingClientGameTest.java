package mezz.jei.fabric.test;

import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.IRecipeLayoutDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.common.Internal;
import mezz.jei.library.transfer.ClientCraftingTransfer;
import mezz.jei.test.lib.JUnitXmlTestReporter;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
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
				cancelBeforeTick(context, server);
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
		closeScreens(ctx);
		server.commandReport("clear @a");
		server.commandReport("give @a " + id + " 16");
		JeiFabricClientGameTestAssertions.waitForAsync(ctx, client -> inventoryCount(client, item) == 16,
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
		ctx.runOnClient(client -> {
			check(!Internal.getServerConnection().isJeiOnServer(), "Server JEI must remain absent");
			var recipe = layout(client, output, input);
			var runtime = Internal.getOptionalJeiRuntime().orElseThrow();
			var gui = runtime.getGuiRuntime().getRecipesGui();
			var parent = (AbstractContainerScreen<?>) gui.getParentScreen().orElseThrow();
			int before = inventoryCount(client, input);
			check(runtime.getRecipeTransferManager().transferRecipe(parent, recipe, client.player, maximum, false).isEmpty(), "Client-only transfer preview should be available");
			check(inventoryCount(client, input) == before && gridCount(parent.getMenu(), input, gridSize) == 0 && parent.getMenu().getCarried().isEmpty() && !ClientCraftingTransfer.isRunning(), "Preview mutated inventory/cursor/queue");
			check(runtime.getRecipeTransferManager().transferRecipe(parent, recipe, client.player, maximum, true).isEmpty(), "Client-only transfer request rejected");
			// API callers may keep the recipe view open; exercise its real parent-menu binding.
			check(gui.isOpen(), "API transfer unexpectedly closed the recipe view");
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
		assertServerInventory(server, "minecraft:oak_log", 16 - expected);
	}
	private static void table(ClientGameTestContext ctx, ExternalTestServer server, boolean max) {
		seed(ctx, server, Items.OAK_PLANKS, "minecraft:oak_planks");
		BlockPos pos = ctx.computeOnClient(client -> client.player.blockPosition().offset(1, 0, 0));
		server.commandReport("setblock " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " minecraft:crafting_table");
		JeiFabricClientGameTestAssertions.waitForAsync(ctx, client -> client.level.getBlockState(pos).is(Blocks.CRAFTING_TABLE), "Synthetic crafting table did not synchronize");
		ctx.runOnClient(client -> client.gameMode.useItemOn(client.player, InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false)));
		JeiFabricClientGameTestAssertions.waitForAsync(ctx, client -> client.gui.screen() instanceof CraftingScreen && client.player.containerMenu.getClass() == CraftingMenu.class, "Vanilla server did not open crafting table");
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
		assertServerInventory(server, "minecraft:oak_planks", 16 - expected);
	}
	private static void cancelBeforeTick(ClientGameTestContext ctx, ExternalTestServer server) {
		seed(ctx, server, Items.OAK_LOG, "minecraft:oak_log");
		ctx.runOnClient(client -> client.gui.setScreen(new InventoryScreen(client.player)));
		request(ctx, Items.OAK_PLANKS, Items.OAK_LOG, false, 4);
		closeScreens(ctx);
		JeiFabricClientGameTestAssertions.waitForAsync(ctx, client -> !ClientCraftingTransfer.isRunning(), "Closed inventory did not cancel transfer");
		// A normal close returns any already-carried ingredients; no custom drop/restore packet is sent.
		assertServerInventory(server, "minecraft:oak_log", 16);
	}
	private static void assertServerInventory(ExternalTestServer server, String id, int expected) {
		String report = server.commandReport("data get entity @a[limit=1] Inventory");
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
			check(count == expected, "Actual vanilla server inventory count differs from planned client transfer");
		} catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
			throw new AssertionError("Could not parse synthetic server inventory report", e);
		}
	}
}
