package com.myname.mymodid.command;

import java.io.BufferedWriter;
import java.io.File;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ChatComponentTranslation;
import net.minecraft.util.ChatStyle;
import net.minecraft.util.EnumChatFormatting;
import net.minecraftforge.fluids.FluidStack;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.myname.mymodid.RecipeDumperUtils;

import codechicken.core.CommonUtils;
import codechicken.nei.ClientHandler;
import codechicken.nei.NEIClientConfig;
import codechicken.nei.PositionedStack;
import codechicken.nei.recipe.GuiCraftingRecipe;
import codechicken.nei.recipe.GuiRecipeTab;
import codechicken.nei.recipe.ICraftingHandler;
import codechicken.nei.recipe.Recipe;
import codechicken.nei.recipe.TemplateRecipeHandler;

/**
 * Command class to dump NotEnoughItems (NEI) and GregTech (GT5) recipes into highly optimized
 * relational JSON database files.
 * * === Database Output Format ===
 * This command outputs four JSON files into the "dumps/" directory:
 * * 1. <baseFilename>.json
 * - Format: Line-delimited JSON objects representing individual recipes.
 * - Fields:
 * - "h" : Integer (ID corresponding to the Recipe Handler in "_handlers.json")
 * - "i" : JsonArray of JsonArrays [[itemID, qty], [itemID, qty], ...] (Optional inputs)
 * - "o" : JsonArray of JsonArrays [[itemID, qty, chance], ...] (Optional outputs; chance is out of 10000)
 * - "f" : JsonArray of JsonArrays [[fluidID, mB], ...] (Optional fluid inputs)
 * - "fo" : JsonArray of JsonArrays [[fluidID, mB, chance], ...] (Optional fluid outputs; chance is out of 10000)
 * - "e" : Integer (GregTech energy consumption in EU/t) (Optional)
 * - "d" : Integer (GregTech processing duration in ticks) (Optional)
 * * 2. <baseFilename>_handlers.json
 * - Format: JSON array of strings containing the handler titles indexed by array index.
 * * 3. <baseFilename>_items.json
 * - Format: JSON array of strings containing item registry/display names indexed by array index.
 * * 4. <baseFilename>_fluids.json
 * - Format: JSON array of strings containing fluid registry/display names indexed by array index.
 */
public class CommandDumpNEIRecipes extends CommandBase {

    @Override
    public String getCommandName() {
        return "dumpneirecipes";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/dumpneirecipes <filename>";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 0; // Allow anyone to execute this command locally
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        final String filename = args.length > 0 ? args[0] : "nei_recipes";
        final File dir = new File(CommonUtils.getMinecraftDir(), "dumps");

        if (!dir.exists()) {
            dir.mkdirs();
        }

        // Run the dump on a separate thread to prevent blocking the game loop
        new RecipeDumpThread(sender, dir, filename).start();
    }

    /**
     * Worker thread that performs the extraction, relational indexing, and file export operations.
     */
    private static class RecipeDumpThread extends Thread {

        private final ICommandSender sender;
        private final File dir;
        private final String baseFilename;
        private ArrayList<ICraftingHandler> craftingHandlers;
        private ArrayList<ICraftingHandler> serialCraftingHandlers;

        // Relational index maps: Name -> Unique Integer ID
        private final Map<String, Integer> handlerMap = new LinkedHashMap<>();
        private final Map<String, Integer> itemMap = new LinkedHashMap<>();
        private final Map<Integer, String> itemDisplayMap = new HashMap<>();
        private final Map<String, Integer> fluidMap = new LinkedHashMap<>();
        private final Map<Integer, String> fluidDisplayMap = new HashMap<>();

        public RecipeDumpThread(ICommandSender sender, File dir, String baseFilename) {
            this.sender = sender;
            this.dir = dir;
            this.baseFilename = baseFilename;
            this.setName("NEI Recipe Dumper");

            this.craftingHandlers = new ArrayList<>();
            this.serialCraftingHandlers = new ArrayList<>();

            // Load NEI blacklist and filter active recipe handlers
            ClientHandler.loadSettingsFile("recipeidblacklist.cfg", lines -> {
                final Set<String> blacklisted = lines.collect(Collectors.toSet());

                this.craftingHandlers = GuiCraftingRecipe.craftinghandlers.stream()
                    .filter(
                        h -> !blacklisted.contains(
                            GuiRecipeTab.getHandlerInfo(h)
                                .getHandlerName()))
                    .collect(Collectors.toCollection(ArrayList::new));

                this.serialCraftingHandlers = GuiCraftingRecipe.serialCraftingHandlers.stream()
                    .filter(
                        h -> !blacklisted.contains(
                            GuiRecipeTab.getHandlerInfo(h)
                                .getHandlerName()))
                    .collect(Collectors.toCollection(ArrayList::new));
            });
        }

        @Override
        public void run() {
            sendChatInfoMessage(sender, "Starting optimized recipe dump (Iterating Handlers)...");
            NEIClientConfig.logger.info("Starting NEI recipe dump...");

            File mainFile = new File(dir, baseFilename + ".json");
            List<ICraftingHandler> allHandlers = new ArrayList<>();

            synchronized (this) {
                if (this.craftingHandlers != null) allHandlers.addAll(this.craftingHandlers);
                if (this.serialCraftingHandlers != null) allHandlers.addAll(this.serialCraftingHandlers);
            }

            Set<String> dumpedRecipes = new HashSet<>();

            try (BufferedWriter writer = Files.newBufferedWriter(mainFile.toPath(), StandardCharsets.UTF_8)) {
                int totalHandlers = allHandlers.size();
                int processedHandlers = 0;

                for (ICraftingHandler handler : allHandlers) {
                    processedHandlers++;

                    String internalName = GuiRecipeTab.getHandlerInfo(handler)
                        .getHandlerName();
                    String displayName = handler.getRecipeName();

                    NEIClientConfig.logger.info(
                        "Processing Handler {}/{} : {} ({})",
                        processedHandlers,
                        totalHandlers,
                        displayName,
                        internalName);

                    ICraftingHandler dumpHandler;
                    try {
                        if (handler instanceof TemplateRecipeHandler) {
                            dumpHandler = ((TemplateRecipeHandler) handler).newInstance();
                        } else {
                            continue;
                        }
                    } catch (Exception e) {
                        NEIClientConfig.logger.error("Could not instantiate handler " + internalName, e);
                        continue;
                    }

                    if (dumpHandler instanceof TemplateRecipeHandler) {
                        TemplateRecipeHandler tHandler = (TemplateRecipeHandler) dumpHandler;
                        String overlayId = tHandler.getOverlayIdentifier();
                        if (overlayId == null) {
                            overlayId = internalName;
                        }

                        try {
                            tHandler.loadCraftingRecipes(overlayId);
                        } catch (Exception e) {
                            NEIClientConfig.logger.error("Error loading recipes for handler " + internalName, e);
                            continue;
                        }

                        // Try to extract cached recipes list via reflection
                        List<?> internalRecipes = null;
                        try {
                            Field f = TemplateRecipeHandler.class.getDeclaredField("arecipes");
                            f.setAccessible(true);
                            internalRecipes = (List<?>) f.get(tHandler);
                        } catch (Exception ignored) {}

                        int numRecipes = tHandler.numRecipes();
                        NEIClientConfig.logger.info("Total recipe found: {}", numRecipes);
                        for (int i = 0; i < numRecipes; i++) {
                            try {
                                Recipe recipe = Recipe.of(tHandler, i);
                                if (recipe.getIngredients()
                                    .isEmpty()
                                    && recipe.getResults()
                                        .isEmpty()) {
                                    continue; // Skip empty boilerplate recipes
                                }

                                JsonObject json = new JsonObject();
                                int hID = getID(handlerMap, displayName);
                                json.addProperty("h", hID);

                                boolean processedAsGT = false;
                                if (internalRecipes != null && i < internalRecipes.size()) {
                                    processedAsGT = processGTRecipe(json, internalRecipes.get(i), internalName);
                                }

                                // Fallback standard extraction if not a GregTech recipe structure
                                if (!processedAsGT) {
                                    JsonArray itemInputs = new JsonArray();
                                    for (Object pStackObj : recipe.getIngredients()) {
                                        ItemStack[] items = extractNEIItems(pStackObj);
                                        if (items != null && items.length > 0 && items[0] != null) {
                                            itemInputs.add(formatStack(items[0]));
                                        }
                                    }
                                    if (itemInputs.size() > 0) json.add("i", itemInputs);

                                    JsonArray itemOutputs = new JsonArray();
                                    for (Object pStackObj : recipe.getResults()) {
                                        ItemStack[] items = extractNEIItems(pStackObj);
                                        if (items != null && items.length > 0 && items[0] != null) {
                                            itemOutputs.add(formatStack(items[0]));
                                        }
                                    }
                                    if (itemOutputs.size() > 0) json.add("o", itemOutputs);
                                }

                                String jsonString = json.toString();
                                if (dumpedRecipes.add(jsonString)) {
                                    writer.write(jsonString);
                                    writer.newLine();
                                }

                            } catch (Exception e) {
                                NEIClientConfig.logger.error("Error dumping recipe #" + i + " for " + internalName, e);
                            }
                        }
                    }
                }

                // Write out the separate indexes to minimize duplicate metadata in the main database
                writeIndexFile(handlerMap, null, "_handlers.json");
                writeIndexFile(itemMap, itemDisplayMap, "_items.json");
                writeIndexFile(fluidMap, fluidDisplayMap, "_fluids.json");

                sendChatInfoMessage(sender, "Dump complete! Check the 'dumps/' directory.");

            } catch (Exception e) {
                sendChatErrorMessage(sender, "Dump failed: " + e.getMessage());
                NEIClientConfig.logger.error("Dump failed", e);
            }
        }

        /**
         * Writes an index map file containing list of mapped entries.
         */
        private void writeIndexFile(Map<String, Integer> map, Map<Integer, String> displayMap, String suffix) {
            try {
                File f = new File(dir, baseFilename + suffix);
                String[] indexArray = new String[map.size()];
                for (Map.Entry<String, Integer> entry : map.entrySet()) {
                    if (entry.getValue() < indexArray.length) {
                        String val = displayMap == null ? entry.getKey() : displayMap.get(entry.getValue());
                        if (val == null) {
                            val = entry.getKey();
                        }
                        indexArray[entry.getValue()] = val;
                    }
                }

                try (BufferedWriter w = Files.newBufferedWriter(f.toPath(), StandardCharsets.UTF_8)) {
                    new Gson().toJson(indexArray, w);
                }
            } catch (Exception e) {
                NEIClientConfig.logger.error("Failed to write index file " + suffix, e);
            }
        }

        /**
         * Helper to get or insert a unique ID for a registered term.
         */
        private int getID(Map<String, Integer> map, String key) {
            if (map.containsKey(key)) {
                return map.get(key);
            }
            int id = map.size();
            map.put(key, id);
            return id;
        }

        /**
         * Robust reflection utility to extract array of ItemStacks from dynamic NEI structures.
         */
        private ItemStack[] extractNEIItems(Object obj) {
            if (obj instanceof PositionedStack) {
                PositionedStack ps = (PositionedStack) obj;
                if (ps.items != null && ps.items.length > 0) return ps.items;
                if (ps.item != null) return new ItemStack[] { ps.item };
            }
            try {
                Class<?> clazz = obj.getClass();
                try {
                    Field itemsField = clazz.getDeclaredField("items");
                    itemsField.setAccessible(true);
                    ItemStack[] items = (ItemStack[]) itemsField.get(obj);
                    if (items != null && items.length > 0) return items;
                } catch (Exception ignored) {}
                try {
                    Field itemField = clazz.getDeclaredField("item");
                    itemField.setAccessible(true);
                    ItemStack item = (ItemStack) itemField.get(obj);
                    if (item != null) return new ItemStack[] { item };
                } catch (Exception ignored) {}
            } catch (Exception ignored) {}
            return null;
        }

        /**
         * Formats an ItemStack into a compact relational JsonArray representing the item ID and stack count.
         * The stack.stackSize == 0 is the definitive GTNH indicator for no-consume/catalyst items.
         */
        private JsonArray formatStack(ItemStack stack) {
            JsonArray arr = new JsonArray();
            String name = "?";

            // Workaround: Temporarily override stack size of 0 to allow the naming utility
            // to resolve catalysts/circuits correctly, then restore it.
            int originalSize = stack.stackSize;
            if (originalSize <= 0) {
                stack.stackSize = 1;
            }

            try {
                name = RecipeDumperUtils.getUniqueName(stack);
            } catch (Exception ignored) {}

            int id = getID(itemMap, name);
            arr.add(new JsonPrimitive(id));

            String displayName = null;
            try {
                displayName = stack.getDisplayName();
            } catch (Exception ignored) {}

            if (displayName == null || displayName.trim()
                .isEmpty()) {
                try {
                    displayName = stack.getUnlocalizedName();
                } catch (Exception ignored) {}
            }

            if (displayName == null || displayName.trim()
                .isEmpty()) {
                displayName = name;
            }

            // Restore state
            stack.stackSize = originalSize;
            itemDisplayMap.put(id, displayName);

            if (stack.stackSize != 1) { // Changed from > 1 to != 1 to capture stackSize 0 (catalysts)
                arr.add(new JsonPrimitive(stack.stackSize));
            }
            return arr;
        }

        private JsonArray formatFluid(Object fluidStackObj) {
            JsonArray arr = new JsonArray();
            String localName = null;
            String unLocalName = "?";
            int amount = 1000;
            try {
                Method getFluidMethod = fluidStackObj.getClass()
                    .getMethod("getFluid");
                Object fluid = getFluidMethod.invoke(fluidStackObj);

                try {
                    Method getLocalizedNameMethod = fluid.getClass()
                        .getMethod("getLocalizedName", fluidStackObj.getClass());
                    localName = (String) getLocalizedNameMethod.invoke(fluid, fluidStackObj);
                } catch (Exception ignored) {}

                unLocalName = RecipeDumperUtils.getUniqueName((FluidStack) fluidStackObj);

                Field amountField = fluidStackObj.getClass()
                    .getField("amount");
                amount = amountField.getInt(fluidStackObj);
            } catch (Exception ignored) {}

            int id = getID(fluidMap, unLocalName);
            arr.add(new JsonPrimitive(id));

            if (localName == null || localName.trim()
                .isEmpty()) {
                localName = unLocalName;
            }

            fluidDisplayMap.put(id, localName);
            arr.add(new JsonPrimitive(amount));
            return arr;
        }

        /**
         * Custom extraction module utilizing reflection to pull recipe fields from the GregTech structure.
         * Catches energy metrics (EUt), cycle durations, chances, and fluid inputs/outputs.
         */
        private boolean processGTRecipe(JsonObject root, Object cachedRecipe, String handlerName) {
            try {
                Field recipeField = null;
                Class<?> clazz = cachedRecipe.getClass();
                while (clazz != null && recipeField == null) {
                    try {
                        recipeField = clazz.getDeclaredField("mRecipe");
                    } catch (NoSuchFieldException e) {
                        clazz = clazz.getSuperclass();
                    }
                }

                if (recipeField == null) return false;

                recipeField.setAccessible(true);
                Object gtRecipe = recipeField.get(cachedRecipe);
                if (gtRecipe == null) return false;

                Class<?> gtRecipeClass = gtRecipe.getClass();
                boolean dataFound = false;

                try {
                    Field eutField = gtRecipeClass.getField("mEUt");
                    root.addProperty("e", eutField.getInt(gtRecipe));
                    Field durationField = gtRecipeClass.getField("mDuration");
                    root.addProperty("d", durationField.getInt(gtRecipe));
                    dataFound = true;
                } catch (Exception ignored) {}

                JsonArray itemInputs = new JsonArray();
                JsonArray fluidInputs = new JsonArray();

                try {
                    Field inputsField = gtRecipeClass.getField("mInputs");
                    Object inputsArray = inputsField.get(gtRecipe);
                    if (inputsArray != null) {
                        int len = Array.getLength(inputsArray);
                        for (int k = 0; k < len; k++) {
                            ItemStack stack = (ItemStack) Array.get(inputsArray, k);
                            if (stack != null) {
                                // Since formatStack handles size 0 beautifully now, we just pass the stack directly
                                itemInputs.add(formatStack(stack));
                            }
                        }
                    }
                    dataFound = true;
                } catch (Exception ignored) {}

                try {
                    Field fluidInputsField = gtRecipeClass.getField("mFluidInputs");
                    Object fluidInputsArray = fluidInputsField.get(gtRecipe);
                    if (fluidInputsArray != null) {
                        int len = Array.getLength(fluidInputsArray);
                        for (int k = 0; k < len; k++) {
                            Object fStack = Array.get(fluidInputsArray, k);
                            if (fStack != null) {
                                fluidInputs.add(formatFluid(fStack));
                            }
                        }
                    }
                    dataFound = true;
                } catch (Exception ignored) {}

                if (itemInputs.size() > 0) root.add("i", itemInputs);
                if (fluidInputs.size() > 0) root.add("f", fluidInputs);

                JsonArray itemOutputs = new JsonArray();
                JsonArray fluidOutputs = new JsonArray();

                int[] chances = null;
                try {
                    Field chancesField;
                    try {
                        chancesField = gtRecipeClass.getField("mChances");
                    } catch (NoSuchFieldException e) {
                        chancesField = gtRecipeClass.getDeclaredField("mChances");
                        chancesField.setAccessible(true);
                    }
                    chances = (int[]) chancesField.get(gtRecipe);
                } catch (Exception ignored) {}

                int itemOutputsCount = 0;
                int fluidOutputsCount = 0;
                Object outputsArray = null;
                Object fluidOutputsArray = null;

                try {
                    Field outputsField = gtRecipeClass.getField("mOutputs");
                    outputsArray = outputsField.get(gtRecipe);
                    if (outputsArray != null) itemOutputsCount = Array.getLength(outputsArray);
                } catch (Exception ignored) {}

                try {
                    Field fluidOutputsField = gtRecipeClass.getField("mFluidOutputs");
                    fluidOutputsArray = fluidOutputsField.get(gtRecipe);
                    if (fluidOutputsArray != null) fluidOutputsCount = Array.getLength(fluidOutputsArray);
                } catch (Exception ignored) {}

                // Handle special exception for Quantum Force Transformer outputs chance calculation
                boolean isQuantumForce = "gtpp.recipe.quantumforcesmelter".equals(handlerName);
                int quantumForceChance = 10000;
                if (isQuantumForce && (itemOutputsCount + fluidOutputsCount) > 0) {
                    quantumForceChance = 10000 / (itemOutputsCount + fluidOutputsCount);
                }

                if (outputsArray != null) {
                    for (int k = 0; k < itemOutputsCount; k++) {
                        ItemStack stack = (ItemStack) Array.get(outputsArray, k);
                        if (stack != null) {
                            JsonArray outArr = formatStack(stack);

                            int currentChance = 10000;
                            if (isQuantumForce) {
                                currentChance = quantumForceChance;
                            } else if (chances != null && k < chances.length) {
                                currentChance = chances[k];
                            }

                            if (currentChance < 10000) {
                                if (outArr.size() == 1) {
                                    outArr.add(new JsonPrimitive(1)); // Make sure stack count occupies index 1
                                }
                                outArr.add(new JsonPrimitive(currentChance));
                            }
                            itemOutputs.add(outArr);
                        }
                    }
                    dataFound = true;
                }

                if (fluidOutputsArray != null) {
                    for (int k = 0; k < fluidOutputsCount; k++) {
                        Object fStack = Array.get(fluidOutputsArray, k);
                        if (fStack != null) {
                            JsonArray fluidArr = formatFluid(fStack);

                            int currentChance = 10000;
                            if (isQuantumForce) {
                                currentChance = quantumForceChance;
                            } else {
                                int chanceIndex = itemOutputsCount + k;
                                if (chances != null && chanceIndex < chances.length) {
                                    currentChance = chances[chanceIndex];
                                }
                            }

                            if (currentChance < 10000) {
                                fluidArr.add(new JsonPrimitive(currentChance));
                            }
                            fluidOutputs.add(fluidArr);
                        }
                    }
                    dataFound = true;
                }

                if (itemOutputs.size() > 0) root.add("o", itemOutputs);
                if (fluidOutputs.size() > 0) root.add("fo", fluidOutputs);

                return dataFound;

            } catch (Exception e) {
                return false;
            }
        }

        private void sendChatInfoMessage(ICommandSender sender, String msg) {
            sender.addChatMessage(
                new ChatComponentTranslation(msg).setChatStyle(new ChatStyle().setColor(EnumChatFormatting.AQUA)));
        }

        private void sendChatErrorMessage(ICommandSender sender, String msg) {
            sender.addChatMessage(
                new ChatComponentTranslation(msg).setChatStyle(new ChatStyle().setColor(EnumChatFormatting.RED)));
        }
    }
}
