package cc.sighs.tactiweave.platform.server.actor;

import net.minecraft.world.entity.EquipmentSlot;

/** Native equipment write generation, separate from stack content and actor instance. */
public interface EquipmentRevisions { long tactiweave$equipmentRevision(EquipmentSlot slot); }
