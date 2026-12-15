package com.butter.opt.server;

import java.util.HashSet;
import java.util.Iterator;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityLookup;

/**
 * An entity's scoreboard tag set ({@code Entity.tags}) that tells the entity lookup holding the entity
 * when a tag comes or goes, whatever changes it ({@code /tag}, loading, a mod writing to
 * {@code entityTags()} directly), so {@link TagSelectorIndex} never goes stale.
 */
public final class TrackingTagSet extends HashSet<String> {
	private final Entity owner;

	public TrackingTagSet(Entity owner) {
		this.owner = owner;
	}

	private TagIndexedLookup index() {
		EntityLookup<?> lookup = ((TaggedEntity) this.owner).butter$lookup();
		return lookup == null ? null : (TagIndexedLookup) lookup;
	}

	@Override
	public boolean add(String tag) {
		boolean added = super.add(tag);
		if (added) {
			TagIndexedLookup index = index();
			if (index != null) {
				index.butter$tagAdded(this.owner, tag);
			}
		}
		return added;
	}

	@Override
	public boolean remove(Object tag) {
		boolean removed = super.remove(tag);
		if (removed && tag instanceof String s) {
			TagIndexedLookup index = index();
			if (index != null) {
				index.butter$tagRemoved(this.owner, s);
			}
		}
		return removed;
	}

	@Override
	public void clear() {
		TagIndexedLookup index = index();
		if (index != null) {
			for (String tag : this) {
				index.butter$tagRemoved(this.owner, tag);
			}
		}
		super.clear();
	}

	@Override
	public Iterator<String> iterator() {
		Iterator<String> it = super.iterator();
		return new Iterator<>() {
			private String last;

			@Override
			public boolean hasNext() {
				return it.hasNext();
			}

			@Override
			public String next() {
				this.last = it.next();
				return this.last;
			}

			@Override
			public void remove() {
				it.remove();
				TagIndexedLookup index = index();
				if (index != null && this.last != null) {
					index.butter$tagRemoved(TrackingTagSet.this.owner, this.last);
				}
			}
		};
	}
}
