package com.myname.mymodid;

import net.minecraftforge.client.ClientCommandHandler;

import com.myname.mymodid.command.CommandDumpNEIRecipes;

import cpw.mods.fml.common.event.FMLInitializationEvent;

public class ClientProxy extends CommonProxy {

    @Override
    public void init(FMLInitializationEvent event) {
        super.init(event);
        // Register the command on the client side only
        ClientCommandHandler.instance.registerCommand(new CommandDumpNEIRecipes());
    }
}
