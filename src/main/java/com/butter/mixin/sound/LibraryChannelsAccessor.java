package com.butter.mixin.sound;

import com.mojang.blaze3d.audio.Library;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** The pool of short (non-streamed) sound channels, to see how full it is. */
@Mixin(Library.class)
public interface LibraryChannelsAccessor {
	@Accessor("staticChannels")
	Library.ChannelPool butter$getStaticChannels();
}
