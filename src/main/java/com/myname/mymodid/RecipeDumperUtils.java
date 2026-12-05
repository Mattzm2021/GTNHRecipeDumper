package com.myname.mymodid;

import net.minecraft.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import cpw.mods.fml.common.registry.GameData;
import cpw.mods.fml.common.registry.GameRegistry;

public class RecipeDumperUtils {

    /**
     * Gets the unique string identifier for an ItemStack.
     * Format: "modid:item_name:metadata{:nbt_hash}"
     *
     * @param stack The ItemStack to identify
     *              * @return A unique string, or "null" if stack is null
     */
    public static String getUniqueName(ItemStack stack) {
        if (stack == null || stack.getItem() == null) {
            return "null";
        }

        // 1. Get the Registry Name
        String registryName = GameData.getItemRegistry()
            .getNameForObject(stack.getItem());

        if (registryName == null) {
            GameRegistry.UniqueIdentifier uid = GameRegistry.findUniqueIdentifierFor(stack.getItem());
            if (uid != null) {
                registryName = uid.toString();
            } else {
                registryName = stack.getUnlocalizedName();
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append(registryName)
            .append(':')
            .append(stack.getItemDamage());

        // CRITICAL FIX: Append NBT data to the unique key.
        // Without this, items like Fluid Cells or Configured Circuits (if NBT based)
        // will collide and overwrite each other's IDs.
        if (stack.stackTagCompound != null) {
            sb.append(':')
                .append(stack.stackTagCompound);
        }

        return sb.toString();
    }

    /**
     * Gets the unique string identifier for a FluidStack.
     * Format: "fluid_internal_name{:nbt_hash}"
     *
     * @param stack The FluidStack to identify
     *              * @return A unique string, or "null" if stack is null
     */
    public static String getUniqueName(FluidStack stack) {
        if (stack == null || stack.getFluid() == null) {
            return "null";
        }

        StringBuilder sb = new StringBuilder();
        sb.append(
            stack.getFluid()
                .getName());

        // Fluids can technically have NBT tags too in 1.7.10
        if (stack.tag != null) {
            sb.append(':')
                .append(stack.tag);
        }

        return sb.toString();
    }
}
