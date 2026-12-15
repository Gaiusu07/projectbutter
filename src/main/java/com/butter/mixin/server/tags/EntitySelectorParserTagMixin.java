package com.butter.mixin.server.tags;

import com.butter.opt.server.TagSelector;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.brigadier.StringReader;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.commands.arguments.selector.EntitySelectorParser;
import net.minecraft.commands.arguments.selector.options.EntitySelectorOptions;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Notes the first positive {@code tag=} option of a selector ({@link com.butter.opt.server.TagSelectorIndex}). */
@Mixin(EntitySelectorParser.class)
public abstract class EntitySelectorParserTagMixin implements TagSelector {
	@Shadow
	@Final
	private StringReader reader;

	@Shadow
	@Final
	private List<Predicate<Entity>> predicates;

	@Unique
	private String butter$requiredTag;

	@Unique
	private net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>> butter$requiredTypeTag;

	@WrapOperation(method = "parseOptions", require = 0,
		at = @At(value = "INVOKE", target = "Lnet/minecraft/commands/arguments/selector/options/EntitySelectorOptions$Modifier;handle(Lnet/minecraft/commands/arguments/selector/EntitySelectorParser;)V"))
	private void butter$noteTag(EntitySelectorOptions.Modifier modifier, EntitySelectorParser parser, Operation<Void> original, @Local(name = "key") String key) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
		int start = this.reader.getCursor();
		int before = this.predicates.size();
		original.call(modifier, parser);
		if (this.predicates.size() != before + 1) {
			return;
		}
		String value = this.reader.getString().substring(start, this.reader.getCursor()).trim();
		if (value.isEmpty() || value.charAt(0) == '!') {
			return;
		}
		if ("tag".equals(key) && this.butter$requiredTag == null) {
			this.butter$requiredTag = value;
		} else if ("type".equals(key) && this.butter$requiredTypeTag == null && value.charAt(0) == '#') {
			net.minecraft.resources.Identifier id = net.minecraft.resources.Identifier.tryParse(value.substring(1));
			if (id != null) {
				this.butter$requiredTypeTag = net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ENTITY_TYPE, id);
			}
		}
	}

	@Inject(method = "getSelector", at = @At("RETURN"))
	private void butter$passTag(CallbackInfoReturnable<EntitySelector> cir) {
		((TagSelector) cir.getReturnValue()).butter$setRequiredTag(this.butter$requiredTag);
		((TagSelector) cir.getReturnValue()).butter$setRequiredTypeTag(this.butter$requiredTypeTag);
	}

	@Override
	public net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>> butter$requiredTypeTag() {
		return this.butter$requiredTypeTag;
	}

	@Override
	public void butter$setRequiredTypeTag(net.minecraft.tags.TagKey<net.minecraft.world.entity.EntityType<?>> tag) {
		this.butter$requiredTypeTag = tag;
	}

	@Override
	public String butter$requiredTag() {
		return this.butter$requiredTag;
	}

	@Override
	public void butter$setRequiredTag(String tag) {
		this.butter$requiredTag = tag;
	}
}
