package cc.sighs.tactiweave.platform.server.action;

import cc.sighs.tactiweave.platform.server.damage.CombatNexusAdapter;
import cc.sighs.tactiweave.platform.spatial.LoadedChunks;
import cc.sighs.tactiweave.domain.encounter.StateView;
import cc.sighs.tactiweave.platform.server.budget.AbilityWorkBudget;
import cc.sighs.tactiweave.platform.server.checkpoint.AbilityCheckpoint;
import cc.sighs.tactiweave.platform.spatial.MinecraftCellProbe;
import cc.sighs.tactiweave.platform.server.entity.LiveActorContext;

import cc.sighs.tactiweave.domain.ability.ProcessState;
import cc.sighs.tactiweave.domain.encounter.operation.NativeObservation;
import cc.sighs.tactiweave.platform.server.ability.NativeObservations;
import cc.sighs.tactiweave.platform.server.ai.MovementPorts;

import cc.sighs.tactiweave.application.planning.MovementPlanner;
import cc.sighs.tactiweave.domain.ability.AbilityDefinition;
import cc.sighs.tactiweave.domain.ability.GrantEvidence;
import cc.sighs.tactiweave.domain.action.ActionIntent;
import cc.sighs.tactiweave.domain.action.ExecutionRequest;
import cc.sighs.tactiweave.domain.encounter.EncounterAuthority;
import cc.sighs.tactiweave.domain.encounter.operation.ActionFailure;
import cc.sighs.tactiweave.domain.encounter.operation.DamageTrace;
import cc.sighs.tactiweave.domain.encounter.operation.ExecutionConclusion;
import cc.sighs.tactiweave.domain.encounter.operation.OperationRecord;
import cc.sighs.tactiweave.domain.resolution.ResolutionContext;
import cc.sighs.tactiweave.domain.resolution.RuleResolver;
import cc.sighs.tactiweave.domain.spatial.GridCell;
import cc.sighs.tactiweave.platform.diagnostics.DebugDiagnostics;
import cc.sighs.tactiweave.platform.network.ActionProtocol;
import cc.sighs.tactiweave.platform.observation.ItemStackFingerprint;
import cc.sighs.tactiweave.platform.projection.PresentationIdentity;
import cc.sighs.tactiweave.platform.server.ability.AbilityAdapterRegistry;
import cc.sighs.tactiweave.platform.server.action.AbilityExecutor;
import cc.sighs.tactiweave.platform.server.actor.ActorEquipment;
import cc.sighs.tactiweave.platform.server.control.VanillaInputPolicy;
import cc.sighs.tactiweave.platform.spatial.AimGeometry;
import cc.sighs.tactiweave.platform.spatial.PreviewPathfinder;
import cc.sighs.tactiweave.platform.spatial.WaypointGeometry;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.registration.NetworkRegistry;

/** Platform execution leases. The engine owns the root, children, resources and durable results. */
public final class ActionExecutionCoordinator {
    final UUID generation;
    final cc.sighs.tactiweave.platform.server.actor.ActorStateAuthority actorStates;
    final ExecutionProcesses processes;
    final cc.sighs.tactiweave.platform.server.movement.MovementExecutionCoordinator movement;
    final cc.sighs.tactiweave.platform.server.world.WorldOutcomeHost worldOutcomes;
    final ActionAdmission admission;
    final ActionCombat combat;
    final ActionEffects effects;
    final ActionEvidence evidence;
    final MinecraftServer server;
    final EncounterAuthority engine;
    private final Map<UUID, Execution> executions = new HashMap<>();
    private final Map<UUID, Execution> releaseFaults = new LinkedHashMap<>();
    private Execution releasing;
    public record ReleaseReconciliation(UUID operation, UUID ownerInstance, long tick, boolean retired) {}
    private final Map<UUID, ReleaseReconciliation> releaseReconciliations = new HashMap<>();
    public ReleaseReconciliation releaseReconciliation(UUID operation) { return releaseReconciliations.get(operation); }
    private boolean closing;
    private long sequence;
    private final SelectedPositionPlanner selectedPositions = new SelectedPositionPlanner(this);
    List<ActionProtocol.PreviewStep> selectedPreviewPath(ServerPlayer player, ActionIntent intent, StateView state) {
        return selectedPositions.accept(player, intent, state);
    }
    private record Selection(ActionProtocol.Query request, ActionProtocol.Options response) {}
    private final Map<UUID, Selection> selections = new HashMap<>();
    private record ContainerPermit(UUID encounter, long round, BlockPos pos, int menu) {}
    private final Map<UUID, ContainerPermit> containers = new HashMap<>();
    public UUID presentationUseId(UUID owner) {
        var execution = executions.get(owner);
        return execution == null ? null : execution.action;
    }
    public boolean mayUseContainer(ServerPlayer player) {
        var permit = containers.get(player.getUUID());
        if (permit == null || !permit.encounter().equals(engine.encounterOf(player.getUUID()))
            || !admission.mayOrganizeInventory(player) || engine.stateView(permit.encounter()).round() != permit.round()
            || player.containerMenu.containerId != permit.menu() || !player.containerMenu.stillValid(player)
            || !player.isWithinBlockInteractionRange(permit.pos(), 0)) return false;
        return player.containerMenu instanceof net.minecraft.world.inventory.ChestMenu;
    }
    public static final class Execution {
        final OperationRecord.Snapshot root;
        final UUID ownerInstance;
        final AbilityExecutor behavior;
        ExecutionRequest ruleRequest;
        UUID targetInstance;
        java.lang.ref.WeakReference<LivingEntity> endpoint;
        UUID useIdentity;
        boolean awaitingRangedRelease;
        AbilityCheckpoint.Healing healing;
        AbilityCheckpoint.ResourceCost resourceCost;
        Integer destroyStart;
        public OperationRecord.Snapshot snapshot() { return root; }
        public UUID actionOperation() { return action; }
        public boolean observedSpawn() { return !spawned.isEmpty(); }
        List<GridCell> path;
        List<ActionProtocol.PreviewStep> preciseRoute = List.of();
        Vec3 routeStart;
        Vec3 boundTargetPosition;
        String routePose;
        final GridCell targetCell;
        final String blockState;
        UUID movement, action;
        UUID releaseAction;
        int actionStep;
        DamageTrace launchTrace;
        AbilityCheckpoint.Phase phase = AbilityCheckpoint.Phase.APPROACH;
        long executionSteps;
        List<GridCell> footprint = List.of();
        Set<Integer> observedSlots = Set.of();
        AbilityCheckpoint.Sample before, observed;
        List<NativeObservation> nativeObservations = List.of();
        final Map<UUID, cc.sighs.tactiweave.domain.encounter.operation.ResolvedDamageStep> damageSteps = new LinkedHashMap<>();
        final List<AbilityCheckpoint.Spawn> spawned = new ArrayList<>();
        AimGeometry.Aim aimBefore, plannedAim;
        TacticalImpact.Prepared preparedImpact;
        String observationFailure = "";
        String runningItemRevision;
        Long runningEquipmentGeneration;
        AbilityCheckpoint.SourceChange sourceChange;
        int cursor;
        int stalled;
        double waypointDistance = Double.MAX_VALUE;
        long startedAt;
        boolean released;
        boolean effectInvoked;
        String releaseFailure = "";
        RuntimeException releaseCause;
        ActionFailure.Details failure = ActionFailure.Details.NONE;
        Vec3 movementStart;
        boolean replanned;
        Execution(OperationRecord.Snapshot root, List<GridCell> path, GridCell targetCell, String blockState, Vec3 position, UUID ownerInstance) {
            this.behavior = cc.sighs.tactiweave.platform.server.action.AbilityExecutors.resolve(root.intent());
            this.root = root; this.path = List.copyOf(path); this.targetCell = targetCell;
            this.ownerInstance = Objects.requireNonNull(ownerInstance);
            this.blockState = blockState; movementStart = position;
        }
    }
    public ActionExecutionCoordinator(MinecraftServer server, EncounterAuthority engine, UUID generation,
            cc.sighs.tactiweave.platform.server.actor.ActorStateAuthority actorStates, ExecutionProcesses processes,
            cc.sighs.tactiweave.platform.server.movement.MovementExecutionCoordinator movement,
            cc.sighs.tactiweave.platform.server.world.WorldOutcomeHost worldOutcomes,
            ActionAdmission admission, ActionCombat combat, ActionEffects effects, ActionEvidence evidence) {
        this.server = server; this.engine = engine; this.generation = generation; this.actorStates = actorStates;
        this.processes = processes; this.movement = movement; this.worldOutcomes = worldOutcomes;
        this.admission = admission; this.combat = combat; this.effects = effects; this.evidence = evidence;
    }
    /** Explicit equipment command followed by a side-effect-free ability query. */
    public ActionProtocol.Options selectAndDiscover(ServerPlayer player, ActionProtocol.Query query) {
        DebugDiagnostics.log("PLAYER_QUERY", () -> "actor=" + player.getUUID() + " query=" + query.query()
            + " encounter=" + query.encounter() + " selection=" + query.revision()
            + " slot=" + query.slot() + " hand=" + query.hand() + " target=" + query.target());
        if (!server.isSameThread()) throw new IllegalStateException("server thread required");
        try {
            admission.requireAbilityWork(player.getUUID(), query.encounter(), AbilityWorkBudget.Work.QUERY);
            validateSelection(player, query);
            var previous = selections.get(player.getUUID());
            if (previous != null && previous.request().equals(query)) return previous.response();
            if (query.hand() == ActionIntent.Hand.MAIN_HAND) {
                player.getInventory().setSelectedSlot(query.slot());
                ((cc.sighs.tactiweave.platform.mixin.server.lifecycle.ActorEquipmentAccess) player).tactiweave$updateEquipment();
            }
            VanillaInputPolicy.correctInventory(player);
            var response = discoverInternal(player, query, false);
            DebugDiagnostics.log("QUERY_RESPONSE", () -> "actor=" + player.getUUID() + " query=" + query.query()
                + " encounter=" + query.encounter() + " selection=" + query.revision() + " slot=" + query.slot()
                + " version=" + response.version() + " item=" + response.item() + " default=" + response.defaultBehavior()
                + " abilities=" + response.abilities().stream().limit(32).map(ActionProtocol.Ability::id).toList()
                + " offers=" + response.offers().size() + " failure=" + response.failure() + " reason=" + response.reason());
            selections.put(player.getUUID(), new Selection(query, response));
            return response;
        } catch (RuntimeException failure) {
            VanillaInputPolicy.correctInventory(player);
            return discoveryFailure(query, failure);
        }
    }
    private void validateSelection(ServerPlayer player, ActionProtocol.Query query) {
        requireOpen();
        if (!this.generation.equals(query.generation())) throw new ActionFailure(ActionFailure.Code.EXPIRED_SESSION, ActionFailure.Retry.REFRESH_AND_REPROPOSE, "expired session");
        requireReleasedControl(player.getUUID());
        if (!query.encounter().equals(engine.encounterOf(player.getUUID()))
            || !admission.mayOrganizeInventory(player)) throw new IllegalStateException("not an interactive member turn");
        if (running(player.getUUID())) throw new IllegalStateException("cannot change selection while plan is running");
        if (query.revision() <= 0 || query.hand() == ActionIntent.Hand.MAIN_HAND && (query.slot() < 0 || query.slot() > 8)
            || query.hand() == ActionIntent.Hand.OFF_HAND && query.slot() != 40) throw new IllegalStateException("invalid selection slot");
        var previous = selections.get(player.getUUID());
        if (previous != null && previous.request().encounter().equals(query.encounter())
            && !previous.request().equals(query) && query.revision() <= previous.request().revision())
            throw ActionFailure.source("stale or conflicting selection");
        if (query.page() != null && (previous == null || !previous.request().encounter().equals(query.encounter())
                || !previous.request().target().equals(query.target()) || previous.request().hand() != query.hand()
                || previous.request().slot() != query.slot() || query.expectedItem() == null
                || !query.expectedItem().equals(previous.response().item())))
            throw ActionFailure.source("ability page selection changed");
        var stack = query.hand() == ActionIntent.Hand.MAIN_HAND ? player.getInventory().getItem(query.slot()) : player.getOffhandItem();
        if (query.expectedItem() != null && (query.expectedItem().slot() != query.slot()
            || !query.expectedItem().revision().equals(ItemStackFingerprint.revision(player, stack))))
            throw ActionFailure.source("selected item changed; select it again");
    }
    private ActionProtocol.Options discoveryFailure(ActionProtocol.Query query, RuntimeException failure) {
        DebugDiagnostics.log("QUERY_REJECTED", () -> "query=" + query.query() + " encounter=" + query.encounter()
            + " selection=" + query.revision() + " slot=" + query.slot() + " hand=" + query.hand()
            + " failure=" + ActionFailure.classify(failure) + " exception=" + DebugDiagnostics.failure(failure));
        return new ActionProtocol.Options(generation, query.encounter(), query.query(), 0, List.of(),
            failure.getMessage() == null ? "discovery unavailable" : failure.getMessage(), query.revision(), null, "", List.of(), "", ActionFailure.classify(failure));
    }
    /** Reads the current equipment only. Never selects, synchronizes inventory, or acquires control. */
    public ActionProtocol.Options discover(ServerPlayer player, ActionProtocol.Query query) {
        return discoverInternal(player, query, true);
    }
    private ActionProtocol.Options discoverInternal(ServerPlayer player, ActionProtocol.Query query, boolean chargeQuery) {
        if (!server.isSameThread()) throw new IllegalStateException("server thread required");
        var offers = new ArrayList<ActionProtocol.Offer>();
        var abilities = new ArrayList<ActionProtocol.Ability>();
        long version = 0;
        try {
            if (!this.generation.equals(query.generation())) throw new ActionFailure(ActionFailure.Code.EXPIRED_SESSION, ActionFailure.Retry.REFRESH_AND_REPROPOSE, "expired session");
            requireReleasedControl(player.getUUID());
            if (!query.encounter().equals(engine.encounterOf(player.getUUID()))
                || !admission.mayOrganizeInventory(player)) throw new IllegalStateException("not an interactive member turn");
            if (running(player.getUUID())) throw new IllegalStateException("cannot change selection while plan is running");
            if (query.revision() <= 0 || query.hand() == ActionIntent.Hand.MAIN_HAND && (query.slot() < 0 || query.slot() > 8)
                || query.hand() == ActionIntent.Hand.OFF_HAND && query.slot() != 40) throw new IllegalStateException("invalid selection slot");
            if (query.hand() == ActionIntent.Hand.MAIN_HAND && query.slot() != player.getInventory().getSelectedSlot())
                throw ActionFailure.source("equipment selection must be confirmed before discovery");
            if (chargeQuery) admission.requireAbilityWork(player.getUUID(), query.encounter(), AbilityWorkBudget.Work.QUERY);
            var selectedStack = query.hand() == ActionIntent.Hand.MAIN_HAND ? player.getInventory().getItem(query.slot()) : player.getOffhandItem();
            if (query.expectedItem() != null && (query.expectedItem().slot() != query.slot()
                || !query.expectedItem().revision().equals(ItemStackFingerprint.revision(player, selectedStack)))) throw ActionFailure.source("selected item changed; select it again");
            var state = engine.stateView(query.encounter()); version = state.version();
            var selected = query.target();
            var actor = actorStates.context(player);
            var actorSnapshot = actorStates.snapshots().capture(actor, state);
            var cursor = query.page();
            if (cursor != null && (cursor.actorVersion() != actorSnapshot.revision().actorState() || cursor.encounterVersion() != version))
                throw ActionFailure.source("ability page changed; refresh selection");
            var bindings = actorSnapshot.abilities().stream()
                .filter(b -> b.definition().activation() == AbilityDefinition.Activation.MANUAL)
                .filter(b -> b.source().hand() == null || b.source().hand() == query.hand())
                .filter(b -> query.selectedAbility() == null || query.selectedAbility().matches(b.id(), b.source()))
                .sorted(java.util.Comparator.comparing(cc.sighs.tactiweave.domain.ability.AbilityBinding::id)
                    .thenComparing(b -> b.source().toString())).toList();
            int offset = cursor == null ? 0 : cursor.offset();
            if (offset > 0 && offset >= bindings.size()) throw ActionFailure.source("ability page expired");
            int end = Math.min(bindings.size(), offset + ActionProtocol.PAGE_SIZE);
            try (var queryService = new cc.sighs.tactiweave.platform.server.query.AbilityQueryService(actorStates.snapshots())) {
                for (var binding : bindings.subList(offset, end)) {
                    var adapter = binding.definition();
                    var source = binding.source();
                    if (source.hand() != null && source.hand() != query.hand()) continue;
                    abilities.add(new ActionProtocol.Ability(adapter.id(), adapter.label(), adapter.kind(), adapter.targets(), source,
                        AbilityAdapterRegistry.facts(adapter.id()).entityGeometry(actor),
                        cc.sighs.tactiweave.platform.spatial.ProjectileProfiles.get(adapter.id())));
                    ActionIntent.Target target = selected;
                    if (!adapter.targets().contains(selected.kind()) && adapter.targets().equals(Set.of(ActionIntent.TargetKind.SELF)))
                        target = new ActionIntent.Target(ActionIntent.TargetKind.SELF, selected.dimension(), null, null, -1, 0, 0, 0);
                    else if (selected.kind() == ActionIntent.TargetKind.BLOCK && adapter.targets().contains(ActionIntent.TargetKind.GROUND)) {
                        BlockPos adjacent = pos(selected.cell()).relative(Direction.values()[selected.face()]);
                        target = new ActionIntent.Target(ActionIntent.TargetKind.GROUND, selected.dimension(), null, cell(adjacent), -1, 0, 0, 0);
                    }
                    if (!adapter.targets().contains(target.kind())) continue;
                    var intent = new ActionIntent(adapter.id(), adapter.kind(), target, source);
                    String reason = "";
                    ActionFailure.Details failure = ActionFailure.Details.NONE;
                    boolean approach = false;
                    try {
                        if (!intent.target().dimension().equals(player.level().dimension().identifier().toString()))
                            throw new IllegalStateException("target dimension changed");
                        if (source.kind() == GrantEvidence.Kind.EQUIPMENT)
                            ActorEquipment.validate(actor, source, source.item().revision());
                        var resolution = queryService.evaluate(actor, actorSnapshot, state, intent);
                        cc.sighs.tactiweave.platform.server.ability.AbilityQueries.requireAccepted(resolution);
                        var targetPosition = targetCell(player, intent);
                        if (targetPosition != null && !LoadedChunks.contains(player.level(), pos(targetPosition)))
                            throw new IllegalStateException("target outside loaded encounter");
                        if (resolution.status() == RuleResolver.Status.REQUIRES_APPROACH) {
                            approach = true;
                            if (state.members().get(player.getUUID()).movementTicks() == 0) reason = "movement budget exhausted";
                            else path(player, intent, state, targetCell(player,intent));
                        }
                    } catch (RuntimeException rejected) { reason = rejected.getMessage() == null ? "behavior unavailable" : rejected.getMessage(); failure = ActionFailure.classify(rejected); }
                    if (!reason.isEmpty() && failure.code() == ActionFailure.Code.NONE) failure = ActionFailure.Details.REJECTED;
                    offers.add(new ActionProtocol.Offer(adapter.label(), intent, reason, approach, failure));
                    if (DebugDiagnostics.enabled()) {
                        var diagnosticOffer = offers.getLast();
                        DebugDiagnostics.log("PLAYER_OFFER", () -> "actor=" + player.getUUID() + " query=" + query.query()
                            + " " + DebugDiagnostics.intent(diagnosticOffer.intent())
                            + " approachRequired=" + diagnosticOffer.approach()
                            + " failure=" + diagnosticOffer.failure() + " reason=" + diagnosticOffer.reason());
                    }
                }
            }
            var response = new ActionProtocol.Options(generation, query.encounter(), query.query(), version, offers, "", query.revision(),
                new ActionIntent.ItemReference(query.slot(), ItemStackFingerprint.revision(player, player.getItemInHand(InteractionHand.valueOf(query.hand().name())))),
                defaultBehavior(player.getItemInHand(InteractionHand.valueOf(query.hand().name())),abilities),
                List.copyOf(abilities), selectedStack.getHoverName().getString(), ActionFailure.Details.NONE,
                new ActionProtocol.Page(offset, version, actorSnapshot.revision().actorState()), end < bindings.size());
            return response;
        } catch (RuntimeException failure) {
            return discoveryFailure(query, failure);
        }
    }
    private static String defaultBehavior(net.minecraft.world.item.ItemStack stack,List<ActionProtocol.Ability> abilities) {
        if (stack.isEmpty()) return "dndturn:intrinsic_melee";
        if (stack.getItem() instanceof net.minecraft.world.item.BlockItem) return "dndturn:place";
        if (stack.getItem() instanceof net.minecraft.world.item.BowItem) return "dndturn:bow";
        if (stack.getItem() instanceof net.minecraft.world.item.CrossbowItem) return "dndturn:crossbow";
        if (stack.getItem() instanceof net.minecraft.world.item.SnowballItem) return "dndturn:snowball";
        if (stack.has(net.minecraft.core.component.DataComponents.CONSUMABLE)) return "dndturn:consume";
        for (var ability:abilities) if (Set.of("dndturn:equip","dndturn:brush","dndturn:spawn_item","dndturn:bucket","dndturn:bottle",
            "dndturn:fishing_rod","dndturn:reel","dndturn:egg","dndturn:experience_bottle","dndturn:splash_potion").contains(ability.id())) return ability.id();
        return "dndturn:melee";
    }
    public void request(ServerPlayer player, ActionProtocol.Request request) {
        submit(actorStates.context(player), request.generation(), request.encounter(), request.operation(), request.version(), request.intent(), request.cancel());
    }
    /** Shared server submission; AI supplies values directly, never a player or a packet. */
    public void submit(LiveActorContext actor, UUID generation, UUID encounter, UUID operation, long version, ActionIntent invocation, boolean cancellation) {
        requireOpen();
        DebugDiagnostics.log("REQUEST", () -> "actor=" + actor.id() + " instance=" + actor.instance()
            + " origin=" + (actor.body() instanceof ServerPlayer ? "PLAYER" : "MOB")
            + " generation=" + generation + " encounter=" + encounter + " op=" + operation
            + " version=" + version + " cancel=" + cancellation + " " + DebugDiagnostics.intent(invocation));
        Objects.requireNonNull(generation); Objects.requireNonNull(encounter); Objects.requireNonNull(operation);
        if (version < 0 || !cancellation && invocation == null || cancellation && invocation != null)
            throw new IllegalArgumentException("invalid submission");
        actor.verifyCurrent();
        LivingEntity player = actor.body();
        if (!server.isSameThread()) throw new IllegalStateException("server thread required");
        boolean created = false;
        boolean mayRecordRejection = false;
        try {
            if (!this.generation.equals(generation)) throw new ActionFailure(ActionFailure.Code.EXPIRED_SESSION, ActionFailure.Retry.REFRESH_AND_REPROPOSE, "expired session");
            var completed = engine.resultFor(encounter, operation);
            var root = completed == null ? engine.pendingOperation(encounter, operation) : completed.snapshot();
            if (root != null) {
                if (root.kind() != OperationRecord.Kind.PLAN || !root.owner().equals(player.getUUID())
                    || !cancellation && (!Objects.equals(root.intent(), invocation) || root.encounterVersion() != version))
                    throw new ActionFailure(ActionFailure.Code.PAYLOAD_CONFLICT, ActionFailure.Retry.QUERY_OPERATION, "operation payload conflict");
                if (completed != null) {
                    DebugDiagnostics.log("REPLAY_RESULT", () -> "op=" + operation + " outcome=" + completed.outcome() + " reason=" + completed.reason());
                    send(player, root, null, false, completed.reason()); return;
                }
                if (cancellation) { cancel(player.getUUID(), "cancelled by player"); return; }
                Execution existing = executions.get(player.getUUID());
                DebugDiagnostics.log("REPLAY_PENDING", () -> "op=" + operation + " actor=" + actor.id());
                send(player, root, existing == null ? null : waypoint(existing), true, "already accepted");
                return;
            }
            if (cancellation) throw new IllegalStateException("unknown plan");
            mayRecordRejection = encounter.equals(engine.encounterOf(player.getUUID()));
            requireReleasedControl(player.getUUID());
            if (!encounter.equals(engine.encounterOf(player.getUUID())) || !admission.maySubmitPlan(actor))
                throw new IllegalStateException("not an interactive member turn");
            var state = engine.stateView(encounter);
            if (state.version() != version) throw ActionFailure.staleEncounter();
            ActionIntent intent = invocation;
            validate(player, intent, state);
            GridCell target = targetCell(player, intent);
            List<ActionProtocol.PreviewStep> precise = intent.approach() == null ? null
                : selectedPreviewPath(actor.requirePlayer(), intent, state);
            List<GridCell> path = precise == null ? path(player, intent, state, target)
                : precise.stream().map(s -> PreviewPathfinder.key(PreviewPathfinder.vector(s.feet()))).toList();
            if (!path.isEmpty() && state.members().get(player.getUUID()).movementTicks() < 1)
                throw new IllegalStateException("movement budget exhausted");
            root = new OperationRecord.Snapshot(operation, null, state.id(), player.getUUID(), player.getUUID(),
                intent.target().entity(), evidence.planClock(), state.version(), cell(player.blockPosition()), target,
                OperationRecord.Kind.PLAN, generation, intent);
            if (!engine.beginOperation(root)) throw new IllegalStateException("action unavailable or another plan pending");
            DebugDiagnostics.log("GATE_ACCEPTED", () -> "op=" + operation + " actor=" + actor.id()
                + " encounter=" + encounter + " phase=" + state.phase() + " version=" + state.version()
                + " resources=" + state.members().get(actor.id()) + " pathNodes=" + path.size());
            Execution execution = new Execution(root, path, target,
                intent.target().kind() == ActionIntent.TargetKind.BLOCK ? actor.level().getBlockState(pos(target)).toString() : "",
                player.position(), instance(player));
            execution.startedAt = evidence.planClock();
            if (intent.target().entity() != null) execution.targetInstance = entityInstance(actor.level().getEntity(intent.target().entity()));
            execution.endpoint = new java.lang.ref.WeakReference<>(player);
            if (precise != null) {
                execution.preciseRoute = precise;
                execution.routeStart = player.position();
                execution.routePose = SelectedPositionPlanner.posture((ServerPlayer)player);
                if (intent.target().entity() != null) execution.boundTargetPosition = actor.level().getEntity(intent.target().entity()).position();
            }
            executions.put(player.getUUID(), execution);
            created = true;
            checkpoint(execution);
            if (!path.isEmpty()) {
                execution.movement = UUID.randomUUID();
                if (player instanceof ServerPlayer input) movement.beginPlanMovement(input, root.operationId(), execution.movement);
                else if (player instanceof Mob mob) movement.beginMobPlanMovement(mob, root, execution.movement, path.getLast());
                else throw new IllegalStateException("movement port unavailable");
                send(player, root, waypoint(execution), true, "approaching");
            } else execute(player, execution);
            resync(player, state.id());
        } catch (RuntimeException failure) {
            DebugDiagnostics.log("SUBMIT_FAILURE", () -> "op=" + operation + " actor=" + actor.id()
                + " failure=" + ActionFailure.classify(failure) + " reason=" + failure.getMessage());
            if (!created && player instanceof Mob && failure instanceof ActionFailure deferred
                && deferred.code() == ActionFailure.Code.EVALUATION_DEFERRED) throw deferred;
            Execution execution = executions.get(player.getUUID());
            if (created && execution != null && execution.root.operationId().equals(operation)) {
                execution.failure = ActionFailure.classify(failure);
                if (execution.action != null) finishAction(player, execution, OperationRecord.Outcome.UNKNOWN, "behavior start outcome uncertain");
                else cancel(player.getUUID(), failure.getMessage());
            }
            else {
                String reason = failure.getMessage() == null ? failure.getClass().getSimpleName() : failure.getMessage();
                if (mayRecordRejection) {
                    var intent = invocation;
                    var rejected = new OperationRecord.Snapshot(operation, null, encounter, player.getUUID(), player.getUUID(),
                        intent.target().entity(), evidence.planClock(), version, cell(player.blockPosition()), intent.target().cell(),
                        OperationRecord.Kind.PLAN, generation, intent);
                    engine.rejectPlan(rejected, reason, ActionFailure.classify(failure));
                    resync(player, encounter);
                }
                if (player instanceof ServerPlayer recipient && NetworkRegistry.hasChannel(recipient.connection, ActionProtocol.Projection.TYPE.id()))
                    PacketDistributor.sendToPlayer(recipient, new ActionProtocol.Projection(generation, encounter,
                        operation, ++sequence, null, false, reason, OperationRecord.Outcome.REJECTED, 0, null, ActionFailure.classify(failure)));
            }
        }
    }
    void validate(LivingEntity player, ActionIntent intent, StateView state) {
        if (!intent.target().dimension().equals(player.level().dimension().identifier().toString()))
            throw new IllegalStateException("target dimension changed");
        var source = intent.source();
        var expectedSource = source;
        Execution active = executions.get(player.getUUID());
        boolean continuing = active != null && active.root.intent().equals(intent)
            && active.root.encounterId().equals(state.id()) && active.action != null
            && engine.pendingOperation(state.id(), active.root.operationId()) != null
            && engine.pendingOperation(state.id(), active.action) != null;

        if (source.kind() == GrantEvidence.Kind.EQUIPMENT) {
            int slot = source.item().slot();
            String expected = active != null && active.root.intent().equals(intent) && active.runningItemRevision != null
                ? active.runningItemRevision : source.item().revision();
            expectedSource = source.withItemRevision(expected);
            if (active != null && active.root.intent().equals(intent) && active.runningEquipmentGeneration != null)
                expectedSource = ActorEquipment.continuing(expectedSource, active.runningEquipmentGeneration);
            ActorEquipment.validate(actorStates.context(player), expectedSource, expected);
        }
        var actor = actorStates.context(player);
        var snapshot = actorStates.snapshots().capture(actor, AbilityAdapterRegistry.definitions().require(intent));
        var context = actorStates.snapshots().capture(actor, snapshot, intent, state, expectedSource,
            continuing ? ResolutionContext.Stage.CONTINUATION : ResolutionContext.Stage.PROPOSAL);
        var resolution = AbilityAdapterRegistry.definitions().resolve(context);
        cc.sighs.tactiweave.platform.server.ability.AbilityQueries.requireAccepted(resolution);
        GridCell target = targetCell(player, intent);
        if (target != null && !LoadedChunks.contains(player.level(), pos(target)))
            throw new IllegalStateException("target outside loaded encounter");
        if (active != null && active.root.intent().equals(intent) && active.root.encounterId().equals(state.id()))
            active.ruleRequest = cc.sighs.tactiweave.application.action.ExecutionRequests.from(active.root.operationId(), context, resolution);
    }
    private List<GridCell> path(LivingEntity player, ActionIntent intent, StateView state, GridCell target) {
        if (canExecute(player, intent, player.position())) return List.of();
        if (target == null) throw new IllegalStateException("target required");
        if (player instanceof Mob mob) {
            var route = List.copyOf(MovementPorts.require(mob).port().plan(
                    actorStates.context(player), state, intent, target,
                    () -> admission.requireAbilityWork(player.getUUID(), state.id(), AbilityWorkBudget.Work.PROBE)));
            if (route.isEmpty() || route.size() > 4096)
                throw new IllegalStateException("invalid movement proposal bounds");
            var modes = engine.movementModes(state.id(), mob.getUUID());
            if (modes != null) for (var cell : route) {
                var pos = new net.minecraft.core.BlockPos(cell.x(), cell.y(), cell.z());
                if (!cc.sighs.tactiweave.platform.spatial.LoadedChunks.contains((ServerLevel) mob.level(), pos))
                    throw new IllegalStateException("movement corridor unavailable");
                var mode = cc.sighs.tactiweave.platform.server.actor.MobMovementBudgets.mode(mob,
                    mob.level().getFluidState(pos).is(net.minecraft.tags.FluidTags.WATER));
                if (modes.select(mode).remaining() == 0) throw new IllegalStateException("movement mode unavailable");
            }
            return route;
        }
        GridCell start = cell(player.blockPosition());
        MinecraftCellProbe worldProbe = new MinecraftCellProbe((ServerLevel)player.level(), player, state.region());
        MovementPlanner.CellProbe probe = new MovementPlanner.CellProbe() {
            public boolean canOccupy(GridCell cell) {
                admission.requireAbilityWork(player.getUUID(), state.id(), AbilityWorkBudget.Work.PROBE);
                return worldProbe.canOccupy(cell);
            }
            public int traversalCost(GridCell from, GridCell to) {
                admission.requireAbilityWork(player.getUUID(), state.id(), AbilityWorkBudget.Work.PROBE);
                return worldProbe.traversalCost(from, to);
            }
        };
        var facts = AbilityAdapterRegistry.facts(intent);
        var context = actorStates.context(player);
        int radius = facts.approachRadius();
        if (radius < 0 || radius > 16) throw new IllegalStateException("approach radius outside supported search bounds");
        var geometry = facts.entityGeometry(context);
        var proposal = MovementPlanner.approach(start, goal -> {
            if (goal.chebyshev(target) > radius || geometry == null && Math.abs((long) goal.y() - target.y()) > 1)
                return false;
            admission.requireAbilityWork(player.getUUID(), state.id(), AbilityWorkBudget.Work.PROBE);
            return probe.canOccupy(goal) && facts.canPlanExecutionFrom(context, intent, point(goal));
        }, 128, 4096, state.region().version(), probe);
        if (proposal.cost() != Integer.MAX_VALUE && MovementPlanner.revalidate(start, proposal, state.region().version(), probe))
            return proposal.cells();
        throw new IllegalStateException("no supported path to execution position");
    }
    private boolean canExecute(LivingEntity player, ActionIntent intent, Vec3 feet) {
        return AbilityAdapterRegistry.facts(intent).canExecute(actorStates.context(player), intent, feet);
    }
    public boolean allowsMove(ServerPlayer player, Vec3 wanted) {
        Execution execution = executions.get(player.getUUID());
        if (execution == null) return true;
        GridCell next = waypoint(execution);
        if (next == null) return false;
        int limit=Math.min(execution.path.size()-1,execution.cursor+(execution.routeStart==null?0:2));
        for (int i=execution.cursor;i<=limit;i++) {
            Vec3 end=routePoint(execution,i), start=i==0
                ? execution.movementStart : routePoint(execution,i-1);
            if (i>execution.cursor) {
                var probe=new PreviewPathfinder(player,engine.stateView(execution.root.encounterId()).region(),
                    () -> admission.requireAbilityWork(player.getUUID(),execution.root.encounterId(),AbilityWorkBudget.Work.PROBE));
                try { if (!probe.edge(start,end)) return false; } catch (ActionFailure exhausted) { return false; }
            }
            if (WaypointGeometry.inCorridor(wanted, start, end, player.maxUpStep())) return true;
        }
        return false;
    }
    public void tick() {
        if (closing) return;
        selections.entrySet().removeIf(e -> !e.getValue().request().encounter().equals(engine.encounterOf(e.getKey())));
        // Retry control cleanup only; immutable terminal evidence and world execution are never replayed.
        int cleanupBudget = Math.min(4, releaseFaults.size());
        for (int i = 0; i < cleanupBudget; i++) {
            var entry = releaseFaults.entrySet().iterator().next();
            Execution fault = entry.getValue();
            releaseFaults.remove(entry.getKey());
            release(fault.endpoint == null ? null : fault.endpoint.get(), fault);
            if (fault.released) releaseFaults.remove(fault.root.owner(), fault);
        }
        if (server.tickRateManager().isFrozen()) return;
        for (UUID owner : List.copyOf(containers.keySet())) {
            ServerPlayer viewer = server.getPlayerList().getPlayer(owner);
            if (viewer == null || !mayUseContainer(viewer)) {
                var permit = containers.remove(owner);
                if (viewer != null && viewer.containerMenu.containerId == permit.menu()) viewer.closeContainer();
            }
        }
        for (Execution execution : List.copyOf(executions.values())) {
            LivingEntity player = resolve(execution.root.owner());
            if (player == null) { cancel(execution.root.owner(), "actor unavailable"); continue; }
            long age = evidence.planClock() - execution.startedAt;
            // Only movement/approach may be force-terminated; actions complete normally.
            if (age >= evidence.executionDeadlineTicks()
                && execution.phase == AbilityCheckpoint.Phase.APPROACH) {
                DebugDiagnostics.log("EXECUTION_DEADLINE", () -> "op=" + execution.root.operationId()
                    + " owner=" + execution.root.owner() + " age=" + age);
                cancel(execution.root.owner(), "EXECUTION_DEADLINE");
                continue;
            }
            try {
                if (!execution.ownerInstance.equals(instance(player))) throw new IllegalStateException("plan owner instance replaced");
                if (!execution.root.encounterId().equals(engine.encounterOf(player.getUUID())) || !player.isAlive())
                    throw new IllegalStateException("plan owner left");
                if (engine.pendingOperation(execution.root.encounterId(), execution.root.operationId()) == null)
                    throw new IllegalStateException("plan no longer pending");
                if (execution.targetInstance != null) {
                    var target = ((ServerLevel)player.level()).getEntity(execution.root.target());
                    if (target==null || !execution.targetInstance.equals(entityInstance(target)))
                        throw ActionFailure.source("target instance replaced");
                }
                if (execution.action != null) {
                    tickAction(player, execution);
                    continue;
                }
                if (execution.movement == null) continue;
                var intent = execution.root.intent();
                validate(player, intent, engine.stateView(execution.root.encounterId()));
                if (!Objects.equals(execution.targetCell, targetCell(player, intent))) throw new IllegalStateException("target moved");
                if (execution.routeStart != null && (!execution.routePose.equals(SelectedPositionPlanner.posture((ServerPlayer)player))
                    || execution.boundTargetPosition != null && !execution.boundTargetPosition.equals(((ServerLevel)player.level()).getEntity(intent.target().entity()).position())))
                    throw ActionFailure.source("preview movement dependencies changed");
                if (player instanceof Mob mob) {
                    movement.observeMobPlanMovement(mob, execution.movement);
                    var movementResult = engine.resultFor(execution.root.encounterId(), execution.movement);
                    if (movementResult != null && movementResult.outcome() == OperationRecord.Outcome.UNKNOWN) {
                        finish(player, execution, OperationRecord.Outcome.UNKNOWN, movementResult.reason());
                        continue;
                    }
                    if (canExecute(player, intent, player.position())) {
                        movement.finishPlanMovement(player.getUUID(), execution.movement);
                        execution.movement = null;
                        execute(player, execution);
                    } else if (!movement.hasMobMoveLease(player.getUUID())) throw new IllegalStateException("navigation ended before execution position");
                    continue;
                }
                tickPlayerApproach((ServerPlayer) player, execution, intent);
            } catch (RuntimeException error) {
                DebugDiagnostics.log("EXECUTION_FAILURE", () -> "op=" + execution.root.operationId()
                    + " child=" + execution.action + " phase=" + execution.phase
                    + " failure=" + ActionFailure.classify(error) + " reason=" + error.getMessage());
                execution.failure = ActionFailure.classify(error);
                if (execution.action == null || execution.awaitingRangedRelease)
                    cancel(execution.root.owner(), error.getMessage());
                else finishAction(player, execution, OperationRecord.Outcome.UNKNOWN, "behavior step outcome uncertain: " + error.getMessage());
            }
        }
    }

    private void tickPlayerApproach(ServerPlayer player, Execution execution, ActionIntent intent) {
        var state = engine.stateView(execution.root.encounterId());
        boolean hasLease = movement.hasPlayerMoveLease(player.getUUID(), execution.movement);
        var movementResult = hasLease ? null : engine.resultFor(state.id(), execution.movement);
        if (movementResult != null && movementResult.outcome() == OperationRecord.Outcome.UNKNOWN) {
            finish(player, execution, OperationRecord.Outcome.UNKNOWN, movementResult.reason());
            return;
        }
        GridCell next = waypoint(execution);
        int advanced = 0;
        while (next != null && advanced < 3 && reachedWaypoint(player.position(), execution)) {
            execution.cursor++;
            advanced++;
            next = waypoint(execution);
        }
        if (advanced > 0) resetWaypointProgress(execution);
        if (next == null) {
            completePlayerApproach(player, execution);
            return;
        }

        if (!hasLease) {
            if (state.members().get(player.getUUID()).movementTicks() == 0)
                throw new IllegalStateException("movement budget exhausted");
            throw new IllegalStateException(movementResult == null ? "movement control interrupted"
                : "movement control interrupted: " + movementResult.reason());
        }

        boolean valid;
        if (execution.routeStart != null) {
            var probe = new PreviewPathfinder(player, state.region(),
                () -> admission.requireAbilityWork(player.getUUID(), state.id(), AbilityWorkBudget.Work.PROBE));
            Vec3 from = execution.cursor == 0 ? execution.routeStart : routePoint(execution, execution.cursor - 1);
            valid = probe.edge(from, routePoint(execution, execution.cursor));
        } else {
            var probe = new MinecraftCellProbe(player.level(), player, state.region());
            GridCell from = execution.cursor == 0 ? cell(BlockPos.containing(execution.movementStart))
                : execution.path.get(execution.cursor - 1);
            valid = probe.canOccupy(next) && (from.equals(next) || probe.traversalCost(from, next) > 0);
        }

        double distance = player.position().distanceTo(routePoint(execution, execution.cursor));
        if (distance < execution.waypointDistance - .05) {
            execution.waypointDistance = distance;
            execution.stalled = 0;
        } else {
            execution.stalled++;
        }
        if (!valid || execution.stalled >= 60) {
            String reason = valid ? "movement made no progress" : "path obstructed";
            if (execution.replanned || (!player.onGround() && !player.isInWater()))
                throw new IllegalStateException(reason);
            replanPlayerApproach(player, execution, intent, state, reason);
        } else if (advanced > 0) {
            send(player, execution.root, next, true, "approaching");
        }
    }

    private void replanPlayerApproach(ServerPlayer player, Execution execution, ActionIntent intent, StateView state,
                                      String interruption) {
        execution.replanned = true;
        List<ActionProtocol.PreviewStep> precise;
        List<GridCell> route;
        try {
            precise = execution.routeStart == null ? null : selectedPreviewPath(player, intent, state);
            route = precise == null ? path(player, intent, state, execution.targetCell)
                : precise.stream().map(step -> PreviewPathfinder.key(PreviewPathfinder.vector(step.feet()))).toList();
        } catch (IllegalStateException failure) {
            if (failure instanceof ActionFailure typed && typed.code() == ActionFailure.Code.EVALUATION_DEFERRED)
                throw typed;
            throw new IllegalStateException(interruption + ": " + failure.getMessage(), failure);
        }
        if (route.isEmpty()) {
            if (!canExecute(player, intent, player.position())) throw new IllegalStateException(interruption);
            completePlayerApproach(player, execution);
            return;
        }

        execution.path = List.copyOf(route);
        execution.movementStart = player.position();
        if (precise != null) {
            execution.preciseRoute = precise;
            execution.routeStart = player.position();
        }
        execution.cursor = 0;
        resetWaypointProgress(execution);
        send(player, execution.root, waypoint(execution), true, "approaching");
    }

    private static void resetWaypointProgress(Execution execution) {
        execution.waypointDistance = Double.MAX_VALUE;
        execution.stalled = 0;
    }

    private void completePlayerApproach(ServerPlayer player, Execution execution) {
        movement.finishPlanMovement(player.getUUID(), execution.movement);
        execution.movement = null;
        execute(player, execution);
    }

    private void execute(LivingEntity player, Execution execution) {
        try (var impact = TacticalImpact.enter(this, actorStates.context(player), execution);
             var applications = effects.applications(() -> execution.action == null ? null : engine.pendingOperation(execution.root.encounterId(), execution.action), List.of(player))) {
        var root = execution.root;
        var intent = root.intent();
        validate(player, intent, engine.stateView(root.encounterId()));
        if (!canExecute(player, intent, player.position())) throw new IllegalStateException("execution position invalidated");
        if (!execution.blockState.isEmpty() && !execution.blockState.equals(player.level().getBlockState(pos(execution.targetCell)).toString()))
            throw new IllegalStateException("target block changed");
        var behavior = execution.behavior;
        var actor = actorStates.context(player);
        // Only the audited pose update precedes sampling. Arbitrary prepare hooks still
        // run after before/checkpoint, so their world effects cannot escape observation.
        execution.plannedAim = AbilityAdapterRegistry.facts(intent).proposedAim(actor, intent);
        if (execution.plannedAim != null) {
            execution.aimBefore = new AimGeometry.Aim(player.getYRot(), player.getXRot());
            PlayerBehavior.applyAim(execution.plannedAim, player);
        }
        execution.footprint = List.copyOf(behavior.prepareObservation(actor, execution));
        execution.observedSlots = Set.copyOf(behavior.observationSlots(actor, intent));
        if (execution.observedSlots.size() > 41 || execution.observedSlots.stream().anyMatch(slot -> slot < 0 || slot > 40))
            throw new IllegalStateException("invalid inventory observation scope");
        if (execution.footprint.size() > 8) throw new IllegalStateException("observation footprint too large");
        execution.before = AbilityObservations.capture(actor, intent, execution.footprint, execution.observedSlots);
        execution.phase = AbilityCheckpoint.Phase.PREPARE;
        checkpoint(execution);
        behavior.prepare(this, actor, execution);
        if (execution.plannedAim != null && (player.getYRot() != execution.plannedAim.yaw()
            || player.getXRot() != execution.plannedAim.pitch()))
            throw new IllegalStateException("prepared orientation changed");
        execution.phase = AbilityCheckpoint.Phase.EXECUTE;
        // Preparation is a distinct boundary: re-capture before the first irreversible native call.
        validate(player, intent, engine.stateView(root.encounterId()));
        if (!canExecute(player, intent, player.position())) throw new IllegalStateException("prepared execution position changed");
        requireRuleRequest(execution);
        checkpoint(execution);
        DebugDiagnostics.log("EXECUTE", () -> "op=" + root.operationId() + " actor=" + root.owner()
            + " instance=" + execution.ownerInstance + " " + DebugDiagnostics.intent(intent));
        behavior.start(this, actor, execution);
            }
    }
    private void tickAction(LivingEntity player, Execution execution) {
        try (var impact = TacticalImpact.enter(this, actorStates.context(player), execution);
             var applications = effects.applications(() -> execution.action == null ? null : engine.pendingOperation(execution.root.encounterId(), execution.action), List.of(player))) {
        var intent = execution.root.intent();
        validate(player, intent, engine.stateView(execution.root.encounterId()));
        if (!canExecute(player, intent, player.position())) throw new IllegalStateException("execution target out of reach");
        var process = processes.require(execution.root.operationId());
        if (process.steps() >= process.definition().maximumSteps()) {
            cancel(execution.root.owner(), "PROCESS_STEP_LIMIT");
            return;
        }
        requireRuleRequest(execution);
        execution.executionSteps = Math.addExact(execution.executionSteps, 1);
        // Commit the bounded step before invoking native code, so a callback cannot outrun its budget.
        checkpoint(execution);
        execution.behavior.tick(this, actorStates.context(player), execution);
        if (executions.get(player.getUUID()) == execution) checkpoint(execution);
            }
    }
    public void worldOutcome(Runnable action) { worldOutcomes.completeWorldOutcome(action); }
    /** Admit a mob created by a summon action into the current encounter. */
    public void joinGeneratedMob(net.minecraft.server.level.ServerPlayer owner, net.minecraft.world.entity.Mob mob,
                                 UUID encounter) {
        effects.joinGeneratedMob(owner, mob, encounter);
    }
    /** Set the symmetric combat relation required before a generated mob can choose a target. */
    public void setHostile(UUID encounter, UUID source, UUID target) {
        engine.setHostile(encounter, source, target, true);
        engine.setHostile(encounter, target, source, true);
    }
    public void beginStep(LivingEntity player, Execution execution) {
        if (!admitStep(player, execution)) throw new IllegalStateException("execution step rejected");
    }

    public TacticalLaunchContext rangedLaunch(LivingEntity actor, Execution execution) {
        var root = execution.root;
        var trace = combat.rangedTrace(actor, root.target(), execution.action, false);
        return new TacticalLaunchContext(actor.getUUID(), root.encounterId(), execution.action,
            root.target(), trace, root.operationId(), root.intent());
    }
    private boolean admitStep(LivingEntity player, Execution execution) {
        return admitStep(player, execution, UUID.randomUUID());
    }
    private boolean admitStep(LivingEntity player, Execution execution, UUID child) {
        var root = execution.root;
        var snapshot = new OperationRecord.Snapshot(child, root.operationId(), root.encounterId(), player.getUUID(), player.getUUID(),
            root.target(), evidence.planClock(), engine.stateView(root.encounterId()).version(), cell(player.blockPosition()), execution.targetCell,
            execution.behavior.definition().executionKind(), generation);
        if (!engine.beginPlanStep(snapshot)) return false;
        execution.action = snapshot.operationId();
        DebugDiagnostics.log("STEP_ACCEPTED", () -> "op=" + snapshot.operationId() + " parent=" + root.operationId()
            + " actor=" + root.owner() + " target=" + root.target() + " kind=" + snapshot.kind());
        return true;
    }
    /** Records each resolved target before submission; submitted or unknown requests are never replayed. */
    public cc.sighs.tactiweave.domain.encounter.operation.ResolvedDamageStep numericalStep(LivingEntity actor, Execution execution,
            LivingEntity target, String stage, String nativeType, String channel, Vec3 center, double radius, List<Integer> dice,
            int bonus, int threshold, boolean success, float rolled, float afterSave, float afterDefense) {
        var root = execution.root;
        UUID request = UUID.nameUUIDFromBytes((root.operationId() + ":" + stage + ":" + target.getUUID())
            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var decision = new cc.sighs.tactiweave.domain.encounter.operation.ResolvedDamageStep(request, target.getUUID(), instance(target),
            stage, nativeType, channel, new cc.sighs.tactiweave.domain.encounter.operation.ResolvedDamageStep.Area(center.x, center.y, center.z, radius), dice, bonus, threshold, success, rolled, afterSave, afterDefense,
            OperationRecord.Outcome.ACCEPTED, 0, 0, 0, false, "prepared");
        var known = execution.damageSteps.get(request);
        if (known != null) {
            if (!known.application(OperationRecord.Outcome.ACCEPTED, 0, 0, 0, false, "prepared").equals(decision))
                throw new IllegalArgumentException("damage step payload conflict");
            return known;
        }
        if (execution.damageSteps.size() >= 63) throw new IllegalStateException("damage step budget exhausted");
        execution.damageSteps.put(request, decision);
        checkpoint(execution);
        var level = (ServerLevel) actor.level();
        var state = engine.stateView(root.encounterId());
        UUID other = engine.encounterOf(target.getUUID());
        if (!root.owner().equals(actor.getUUID()) || !execution.ownerInstance.equals(instance(actor))
                || engine.pendingOperation(root.encounterId(), execution.action) == null
                || target.level() != level || level.getEntity(target.getUUID()) != target || !target.isAlive()
                || !LoadedChunks.contains(level, target.blockPosition()) || !level.getWorldBorder().isWithinBounds(target.blockPosition())
                || target.getUUID().equals(root.intent().target().entity()) && (!instance(target).equals(execution.targetInstance)
                    || !canExecute(actor, root.intent(), actor.position())
                    || root.intent().source().kind() == GrantEvidence.Kind.PERSISTENT && !sourceStillGranted(actor, root.intent()))
                || other != null && !other.equals(root.encounterId()) || !decision.area().contains(target.getX(), target.getY(), target.getZ())) {
            var rejected = decision.application(OperationRecord.Outcome.REJECTED, 0, 0, 0, false, "target or parent unavailable");
            execution.damageSteps.put(request, rejected); checkpoint(execution); return rejected;
        }
        if (afterDefense == 0) {
            var zero = decision.application(OperationRecord.Outcome.COMPLETED, 0, 0, 0, false, "no numerical application");
            execution.damageSteps.put(request, zero); checkpoint(execution); return zero;
        }
        UUID permit = UUID.randomUUID();
        engine.issueOutcomePermit(new EncounterAuthority.OutcomePermit(permit, root.encounterId(), execution.action,
            actor.getUUID(), Set.of(target.getUUID()), Set.of(state.phase()),
            1, state.round(), true));
        var child = new OperationRecord.Snapshot(request, execution.action, root.encounterId(), actor.getUUID(), actor.getUUID(),
            target.getUUID(), evidence.planClock(), engine.stateView(root.encounterId()).version(), cell(actor.blockPosition()),
            cell(target.blockPosition()), OperationRecord.Kind.DAMAGE, generation);
        if (!engine.beginOperation(child, permit)) {
            engine.revokeEffectPermit(root.encounterId(), permit);
            var rejected = decision.application(OperationRecord.Outcome.REJECTED, 0, 0, 0, false, "damage child rejected");
            execution.damageSteps.put(request, rejected); checkpoint(execution); return rejected;
        }
        var result = decision.application(OperationRecord.Outcome.UNKNOWN, 0, 0, 0, true, "submitted");
        execution.damageSteps.put(request, result); checkpoint(execution);
        float healthBefore = target.getHealth(), absorptionBefore = target.getAbsorptionAmount();
        try {
            var runtime = cc.sighs.tactiweave.platform.server.runtime.ServerRuntime.encounters(level.getServer());
            var receipt = CombatNexusAdapter.apply(level, actor, target,
                CombatNexusAdapter.issueDamage(level, request), nativeType, channel, afterDefense, new cc.sighs.tactiweave.platform.server.damage.DamageAttempt() {
                    public boolean cancelDamageAttempt(LivingEntity subject, net.minecraft.world.damagesource.DamageSource source, float amount, UUID operation) {
                        boolean cancelled = runtime.combat().cancelDamageAttempt(subject, source, amount, operation);
                        return cancelled || !decision.instance().equals(instance(subject))
                            || !decision.area().contains(subject.getX(), subject.getY(), subject.getZ());
                    }
                    public net.minecraft.world.entity.Entity damageBody(LivingEntity subject, UUID operation) { return runtime.combat().damageBody(subject, operation); }
                });
            result = decision.application(receipt.outcome(), receipt.health(), receipt.absorption(), receipt.shields(), true, receipt.reason());
            DebugDiagnostics.log("DAMAGE_APPLIED", () -> "op=" + root.operationId() + " actor=" + actor.getUUID()
                + " target=" + target.getUUID() + " amount=" + afterDefense
                + " health=" + healthBefore + "->" + target.getHealth()
                + " absorption=" + absorptionBefore + "->" + target.getAbsorptionAmount()
                + " receiptHealthLoss=" + receipt.health() + " receiptAbsorption=" + receipt.absorption());
        } catch (RuntimeException failure) {
            result = decision.application(OperationRecord.Outcome.UNKNOWN, 0, 0, 0, true, failure.getClass().getSimpleName());
        }
        execution.damageSteps.put(request, result); checkpoint(execution);
        engine.publish(root.encounterId(), request, 0, result.outcome(), result.reason(), 0, result.healthLoss(), true);
        engine.revokeEffectPermit(root.encounterId(), permit);
        return result;
    }

    public void acceptTurnBenefit(Execution e) {
        var benefit = Objects.requireNonNull(e.behavior.turnBenefit(), "ability has no turn benefit");
        engine.acceptTurnBenefit(e.root.encounterId(), e.action, benefit.grantAction(), benefit.dodge(), benefit.disengage(), benefit.oncePerTurn());
        e.actionStep++;
    }
    public void acceptWithResources(ServerPlayer player, Execution execution, Map<String, Integer> costs) {
        var root = execution.root;
        var resources = new cc.sighs.tactiweave.platform.server.character.CharacterResources(player);
        if (execution.resourceCost != null) throw new IllegalStateException("cost already submitted");
        UUID child = UUID.nameUUIDFromBytes((root.operationId() + "/resource-step").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        execution.resourceCost = new AbilityCheckpoint.ResourceCost(costs, AbilityCheckpoint.CostStage.PREFLIGHT, child);
        checkpoint(execution);
        var hold = resources.reserve(root.operationId(), costs);
        execution.resourceCost = execution.resourceCost.at(AbilityCheckpoint.CostStage.HELD);
        checkpoint(execution);
        try {
            if (!admitStep(player, execution, child)) throw new IllegalStateException("execution step rejected");
            if (execution.behavior.turnBenefit() != null) acceptTurnBenefit(execution);
            else {
                engine.publish(root.encounterId(), execution.action, execution.actionStep, OperationRecord.Outcome.ACCEPTED,
                    execution.behavior.label(), 0, 0, false);
                execution.actionStep++;
            }
        } catch (RuntimeException failure) {
            boolean accepted = engine.acceptedResourceStep(root.encounterId(), root.operationId(), child);
            execution.resourceCost = execution.resourceCost.at(accepted ? AbilityCheckpoint.CostStage.ACCEPTED : AbilityCheckpoint.CostStage.DECLINED);
            checkpoint(execution);
            resources.settle(hold, accepted);
            throw failure;
        }
        execution.resourceCost = execution.resourceCost.at(AbilityCheckpoint.CostStage.ACCEPTED);
        checkpoint(execution);
        resources.settle(hold, true);
        execution.resourceCost = execution.resourceCost.at(AbilityCheckpoint.CostStage.CONFIRMED);
        checkpoint(execution);
    }
    private boolean sourceStillGranted(LivingEntity body, ActionIntent intent) {
        var actor = actorStates.context(body);
        var definition = AbilityAdapterRegistry.definitions().require(intent);
        return actorStates.snapshots().capture(actor, definition).abilities().stream().anyMatch(binding ->
            binding.id().equals(intent.behaviorId())
                && binding.source().equals(intent.source()));
    }

    public void finishHealing(ServerPlayer player, Execution execution, LivingEntity target, List<Integer> dice, int modifier) {
        finishHealing((LivingEntity) player, execution, target, dice, modifier);
    }
    public void finishHealing(LivingEntity healer, Execution execution, LivingEntity target, List<Integer> dice, int modifier) {
        if (execution.healing != null) throw new IllegalStateException("healing already submitted");
        var intent = execution.root.intent();
        var targetId = intent.target().kind() == ActionIntent.TargetKind.SELF ? healer.getUUID() : intent.target().entity();
        if (!healer.isAlive() || healer.isRemoved() || !instance(healer).equals(execution.ownerInstance)
                || target.isRemoved() || !target.isAlive() || healer.level().getEntity(targetId) != target
                || !engine.stateView(execution.root.encounterId()).members().containsKey(targetId)
                || target != healer && !instance(target).equals(execution.targetInstance)
                || !canExecute(healer, intent, healer.position()))
            throw new IllegalStateException("healing target changed");
        if (!sourceStillGranted(healer, intent))
            throw ActionFailure.source("healing source changed");
        int amount = Math.max(0, Math.addExact(modifier, dice.stream().mapToInt(Integer::intValue).sum()));
        execution.healing = new AbilityCheckpoint.Healing(targetId, instance(target), dice, modifier, amount, "SUBMITTED", 0);
        checkpoint(execution);
        var settled = CombatNexusAdapter.heal((ServerLevel) healer.level(),
            healer, target, intent.behaviorId(), amount);
        execution.healing = new AbilityCheckpoint.Healing(targetId, instance(target), dice, modifier, amount,
            settled.outcome().name(), settled.actualRecovery());
        checkpoint(execution);
        var outcome = switch (settled.outcome()) {
            case UNKNOWN -> OperationRecord.Outcome.UNKNOWN;
            case PARTIAL -> OperationRecord.Outcome.PARTIAL;
            case DEAD_TARGET, CANCELLED, REJECTED -> OperationRecord.Outcome.REJECTED;
            default -> OperationRecord.Outcome.COMPLETED;
        };
        finishAction(healer, execution, outcome, execution.behavior.label() + ": " + settled.outcome());
    }
    public void accept(LivingEntity player, Execution execution, String reason) {
        DebugDiagnostics.log("BEHAVIOR_ACCEPTED", () -> "op=" + execution.root.operationId()
            + " child=" + execution.action + " reason=" + reason);
        engine.publish(execution.root.encounterId(), execution.action, execution.actionStep++, OperationRecord.Outcome.ACCEPTED, reason, 0, 0, false);
        send(player, execution.root, null, true, reason);
    }
    public void finishAction(LivingEntity player, Execution execution, OperationRecord.Outcome outcome, String reason) {
        worldOutcomes.completeWorldOutcome(() -> finishActionWithEffects(player, execution, outcome, reason));
    }
    private void finishActionWithEffects(LivingEntity player, Execution execution, OperationRecord.Outcome outcome, String reason) {
        if (player.isAlive() && !player.isRemoved())
            effects.drainImmediateTriggers(actorStates.context(player), execution.root.encounterId(), execution.action);
        observe(player, execution);
        release(player, execution);
        if (!execution.observationFailure.isEmpty()) outcome = OperationRecord.Outcome.UNKNOWN;
        engine.publish(execution.root.encounterId(), execution.action, execution.actionStep++, outcome, reason, 0, 0, true);
        execution.action = null;
        if (player instanceof ServerPlayer inventory) VanillaInputPolicy.correctInventory(inventory);
        finish(player, execution, outcome, reason);
    }
    void observeMenu(ServerPlayer player, Execution execution) {
        if (player.containerMenu instanceof net.minecraft.world.inventory.ChestMenu)
            containers.put(player.getUUID(), new ContainerPermit(execution.root.encounterId(),
                engine.stateView(execution.root.encounterId()).round(), pos(execution.targetCell), player.containerMenu.containerId));
        else if (player.containerMenu != player.inventoryMenu) player.closeContainer();
    }
    private void observe(LivingEntity player, Execution execution) {
        if (execution.before == null || execution.phase == AbilityCheckpoint.Phase.TERMINAL) return;
        captureFinalObservation(player, execution);
        execution.phase = AbilityCheckpoint.Phase.OBSERVE;
        checkpoint(execution);
    }
    void captureFinalObservation(LivingEntity player, Execution execution) {
        if (execution.before == null || execution.phase == AbilityCheckpoint.Phase.TERMINAL) return;
        try {
            if (player == null || !execution.root.owner().equals(player.getUUID())
                    || !execution.ownerInstance.equals(instance(player)))
                throw new IllegalStateException("observation owner instance unavailable");
            execution.observed = AbilityObservations.capture(actorStates.context(player), execution.root.intent(), execution.footprint, execution.observedSlots);
            execution.observed = withSpawns(execution.observed, execution);
            execution.nativeObservations = NativeObservations.REGISTRY.validate(
                    execution.behavior.observeNative(actorStates.context(player), execution.root.operationId(), execution.root.intent()),
                    Set.of(), execution.root.operationId());
            NativeObservations.REGISTRY.validate(execution.nativeObservations,
                    execution.behavior.requiredObservations(), execution.root.operationId());
            execution.observationFailure = "";
        } catch (RuntimeException unavailable) {
            // Earlier confirmed samples remain useful, but cannot masquerade as final observation.
            execution.observationFailure = "final observation unavailable: " + unavailable.getClass().getSimpleName();
        }
    }
    private static AbilityCheckpoint.Sample withSpawns(AbilityCheckpoint.Sample sample, Execution execution) {
        return new AbilityCheckpoint.Sample(sample.items(), sample.blocks(), sample.bodies(), execution.spawned);
    }
    /** Called immediately after an audited synchronous use hook, never by validation or discovery. */
    void confirmSourceChange(ServerPlayer player, Execution execution) {
        if (execution.root.intent().source().kind() != GrantEvidence.Kind.EQUIPMENT) return;
        String previous = execution.runningItemRevision == null ? execution.root.intent().source().item().revision() : execution.runningItemRevision;
        execution.runningEquipmentGeneration = ActorEquipment.generation(actorStates.context(player), execution.root.intent().source().hand());
        String current = ItemStackFingerprint.revision(player, PlayerBehavior.stack(player, execution.root.intent()));
        if (current.equals(previous)) return;
        execution.sourceChange = new AbilityCheckpoint.SourceChange(execution.executionSteps, previous, current);
        execution.runningItemRevision = current;
        execution.observed = AbilityObservations.capture(actorStates.context(player), execution.root.intent(), execution.footprint, execution.observedSlots);
        execution.observed = withSpawns(execution.observed, execution);
        checkpoint(execution);
    }
    private void checkpoint(Execution e) {
        if (processes.find(e.root.operationId()) == null)
            processes.open(e.root.operationId(), e.behavior.processDefinition(),
                    new ProcessState.Owner(
                            ProcessState.Ownership.ACTOR, e.root.owner()),
                    e.root.operationId(), e.root.operationId(), e.root.encounterId(), e.ownerInstance,
                    engine.movementTicksPerTurn(e.root.encounterId()), e.phase.name());
        var terminal = e.phase == AbilityCheckpoint.Phase.TERMINAL ? engine.resultFor(e.root.encounterId(), e.root.operationId()) : null;
        processes.observe(e.root.operationId(), e.phase.name(), e.executionSteps,
                e.phase == AbilityCheckpoint.Phase.EXECUTE,
                !e.releaseFailure.isEmpty() ? ProcessState.Release.FAILED
                        : e.released ? ProcessState.Release.RELEASED
                        : ProcessState.Release.HELD,
                terminal == null ? null : terminal.outcome(), terminal == null ? e.releaseFailure : terminal.reason());
        evidence.recordAbilityCheckpoint(new AbilityCheckpoint(e.root.operationId(), e.root.encounterId(), e.root.owner(),
            e.ownerInstance, e.root.intent(), e.phase, e.behavior.executionClock(), evidence.planClock(), e.executionSteps, e.movement, e.action,
            e.before, e.observed, e.sourceChange, e.observationFailure, !e.releaseFailure.isEmpty() ? AbilityCheckpoint.Release.FAILED : e.released ? AbilityCheckpoint.Release.RELEASED : AbilityCheckpoint.Release.HELD,
            e.releaseFailure, e.ruleRequest, e.nativeObservations, List.copyOf(e.damageSteps.values()), e.healing, e.resourceCost));
    }
    private void requireRuleRequest(Execution execution) {
        var request = execution.ruleRequest;
        if (request == null || !execution.root.operationId().equals(request.operation())
                || !execution.ownerInstance.equals(request.instance())
                || !execution.root.intent().equals(request.intent())
                || !execution.behavior.definition().cost().equals(request.cost())
                || !execution.behavior.id().equals(request.executor()))
            throw new IllegalStateException("native execution lacks matching rule request");
    }
    public boolean runningIn(UUID encounter) { return executions.values().stream().anyMatch(e -> e.root.encounterId().equals(encounter)); }
    public boolean running(UUID owner) { return executions.containsKey(owner); }
    public boolean controlFault(UUID owner) { return releaseFaults.containsKey(owner); }
    void verifyContext(LiveActorContext actor, Execution execution, boolean release) {
        if (!server.isSameThread() || execution.released
            || !execution.root.owner().equals(actor.id()) || !execution.ownerInstance.equals(actor.instance())
            || executions.get(actor.id()) != execution
                && (!release || releaseFaults.get(actor.id()) != execution && releasing != execution))
            throw new IllegalStateException("execution context revoked");
        if (!release) {
            actor.verifyCurrent();
            if (!execution.root.encounterId().equals(engine.encounterOf(actor.id()))
                || engine.pendingOperation(execution.root.encounterId(), execution.root.operationId()) == null
                || cc.sighs.tactiweave.platform.server.action.AbilityExecutors.resolve(execution.root.intent()) != execution.behavior)
                throw new IllegalStateException("execution binding invalidated");
        }
    }
    private void requireReleasedControl(UUID owner) {
        if (controlFault(owner)) throw new ActionFailure(ActionFailure.Code.CONTROL_FAULT,
            ActionFailure.Retry.RECOVERY_REVIEW, "previous control release requires reconciliation");
    }
    static UUID instance(LivingEntity player) {
        return entityInstance(player);
    }
    private static UUID entityInstance(net.minecraft.world.entity.Entity player) {
        // Required Entity mixin implements PresentationIdentity on both physical sides.
        if (!((Object)player instanceof PresentationIdentity identity))
            throw new IllegalStateException("required entity instance bridge missing");
        return identity.tactiweave$presentationInstance();
    }
    private void release(LivingEntity player, Execution execution) {
        if (execution.released) return;
        if (execution.releaseAction == null) execution.releaseAction = execution.action;
        Execution previousRelease = releasing;
        releasing = execution;
        try {
            movement.finishPlanMovement(execution.root.owner(), execution.movement);
            LivingEntity old = execution.endpoint == null ? null : execution.endpoint.get();
            boolean retired = old == null || old.isRemoved()
                || ((ServerLevel)old.level()).getEntity(old.getUUID()) != old && server.getPlayerList().getPlayer(old.getUUID()) != old;
            if (!retired) {
                if (!execution.ownerInstance.equals(instance(old)))
                    throw new IllegalStateException("owner instance unavailable; release requires recovery review");
                execution.behavior.release(this, actorStates.context(old), execution);
            }
            execution.released = true;
            if (!execution.releaseFailure.isEmpty()) {
                releaseReconciliations.put(execution.root.operationId(),
                    new ReleaseReconciliation(execution.root.operationId(), execution.ownerInstance, evidence.planClock(), retired));
                evidence.recordReleaseReconciliation(execution.root.operationId(), retired);
            }
            releaseFaults.remove(execution.root.owner(), execution);
            if (execution.endpoint != null) execution.endpoint.clear();
        } catch (RuntimeException failure) {
            execution.releaseFailure = "control release failed: " + failure.getClass().getSimpleName();
            if (execution.releaseCause == null) execution.releaseCause = failure;
            else if (execution.releaseCause != failure) execution.releaseCause.addSuppressed(failure);
            releaseFaults.put(execution.root.owner(), execution);
        } finally {
            releasing = previousRelease;
        }
    }
    public void cancel(UUID owner, String reason) {
        Execution execution = executions.get(owner);
        if (execution == null) return;
        if (processes.find(execution.root.operationId()) != null)
            processes.requestCancel(execution.root.operationId());
        LivingEntity player = resolve(owner);
        if (player != null && execution.ownerInstance.equals(instance(player))) try { execution.behavior.requestCancel(this, actorStates.context(player), execution); }
        catch (RuntimeException failure) {
            execution.releaseFailure = "cancel request failed: " + failure.getClass().getSimpleName();
            releaseFaults.put(owner, execution);
        }
        release(player, execution);
        if (execution.action != null && engine.encounterIds().contains(execution.root.encounterId())
            && engine.pendingOperation(execution.root.encounterId(), execution.action) != null) {
            captureFinalObservation(player, execution);
            String detail = reason == null ? "interrupted" : reason;
            boolean observed = execution.observationFailure.isEmpty();
            if (execution.awaitingRangedRelease && observed) {
                engine.interruptRangedStep(execution.root.encounterId(), execution.action, execution.actionStep++, detail,
                    execution.spawned.isEmpty(), execution.released && execution.releaseFailure.isEmpty(),
                    execution.before != null && execution.before.equals(execution.observed));
            } else {
                engine.publish(execution.root.encounterId(), execution.action, execution.actionStep++,
                    observed ? OperationRecord.Outcome.INTERRUPTED : OperationRecord.Outcome.UNKNOWN, detail, 0, 0, true);
            }
            execution.action = null;
        }
        finish(player, execution, OperationRecord.Outcome.INTERRUPTED, reason == null ? "interrupted" : reason);
    }
    void finish(LivingEntity player, Execution execution, OperationRecord.Outcome outcome, String reason) {
        var root = execution.root;
        observe(player, execution);
        if (!execution.observationFailure.isEmpty()) outcome = OperationRecord.Outcome.UNKNOWN;
        release(player, execution);
        var conclusion = new ExecutionConclusion(outcome, execution.releaseFailure.isEmpty()
            ? ExecutionConclusion.Release.RELEASED : ExecutionConclusion.Release.FAILED, execution.releaseFailure);
        // Unknown world effects always require reconciliation, even when validation also failed.
        var failure = outcome == OperationRecord.Outcome.UNKNOWN ? ActionFailure.Details.UNKNOWN
            : !execution.releaseFailure.isEmpty()
                ? new ActionFailure.Details(ActionFailure.Code.CONTROL_FAULT, ActionFailure.Retry.RECOVERY_REVIEW)
            : execution.failure.code() != ActionFailure.Code.NONE ? execution.failure
            : outcome == OperationRecord.Outcome.REJECTED ? ActionFailure.Details.REJECTED : ActionFailure.Details.NONE;
        if (engine.encounterIds().contains(root.encounterId()) && engine.pendingOperation(root.encounterId(), root.operationId()) != null)
            engine.publish(root.encounterId(), root.operationId(), 0, conclusion.outcome(), reason, 0, 0, true, null, conclusion, failure);
        execution.phase = AbilityCheckpoint.Phase.TERMINAL;
        checkpoint(execution);
        executions.remove(root.owner());
        var terminal = engine.resultFor(root.encounterId(), root.operationId());
        var observedOutcome = outcome;
        DebugDiagnostics.log("TERMINAL", () -> "op=" + root.operationId() + " encounter=" + root.encounterId()
            + " actor=" + root.owner() + " worldOutcome=" + observedOutcome + " release=" + conclusion.release()
            + " outcome=" + (terminal == null ? "UNPUBLISHED" : terminal.outcome())
            + " failure=" + failure + " reason=" + (terminal == null ? "no authoritative result" : terminal.reason())
            + " movement=" + (terminal == null ? 0 : terminal.actualMovementTicks())
            + " damage=" + (terminal == null ? 0 : terminal.actualDamage()));
        if (terminal != null) reason = terminal.reason();
        if (player != null) { resync(player, root.encounterId()); send(player, root, null, false, reason); }
    }
    void send(LivingEntity player, OperationRecord.Snapshot root, GridCell point, boolean running, String reason) {
        send(player, root.encounterId(), root.operationId(), point, running, reason);
    }
    private void send(LivingEntity player, UUID encounter, UUID operation, GridCell point, boolean running, String reason) {
        if (!(player instanceof ServerPlayer recipient) || !NetworkRegistry.hasChannel(recipient.connection, ActionProtocol.Projection.TYPE.id())) return;
        var result = running ? null : engine.resultFor(encounter, operation);
        var message = result != null && result.snapshot().kind() == OperationRecord.Kind.PLAN
            ? ActionProtocol.Projection.terminal(generation, ++sequence, result)
            : new ActionProtocol.Projection(generation, encounter, operation, ++sequence, point, running, reason,
                running ? null : OperationRecord.Outcome.REJECTED, 0);
        var execution = executions.get(player.getUUID());
        if (running && execution != null && execution.root.operationId().equals(operation) && execution.routeStart != null)
            message = new ActionProtocol.Projection(message.generation(), message.encounter(), message.operation(), message.sequence(),
                message.waypoint(), true, message.reason(), null, message.version(), null, message.failure(), execution.preciseRoute, execution.cursor);
        PacketDistributor.sendToPlayer(recipient, message);
    }
    static GridCell targetCell(LivingEntity player, ActionIntent intent) {
        if (intent.target().kind() == ActionIntent.TargetKind.ENTITY) {
            var target = ((ServerLevel)player.level()).getEntity(intent.target().entity());
            if (target == null) throw new IllegalStateException("target unavailable");
            return cell(target.blockPosition());
        }
        return intent.target().cell();
    }
    private LivingEntity resolve(UUID owner) {
        for (var level : server.getAllLevels()) if (level.getEntity(owner) instanceof LivingEntity living) return living;
        return null;
    }
    private void resync(LivingEntity body, UUID encounter) {
        if (body instanceof ServerPlayer player) admission.resyncMember(player, encounter);
    }
    private static GridCell waypoint(Execution execution) { return execution.cursor < execution.path.size() ? execution.path.get(execution.cursor) : null; }
    private static boolean reachedWaypoint(Vec3 position, Execution e) {
        return WaypointGeometry.reached(position, routePoint(e, e.cursor), e.routeStart != null,
            e.cursor == e.path.size() - 1);
    }
    private static Vec3 routePoint(Execution e, int index) {
        return e.routeStart == null ? point(e.path.get(index)) : PreviewPathfinder.vector(e.preciseRoute.get(index).feet());
    }
    static GridCell cell(BlockPos pos) { return new GridCell(pos.getX(), pos.getY(), pos.getZ()); }
    static BlockPos pos(GridCell cell) { return new BlockPos(cell.x(), cell.y(), cell.z()); }
    static Vec3 point(GridCell cell) { return new Vec3(cell.x() + .5, cell.y(), cell.z() + .5); }
    private void requireOpen() {
        if (closing) throw new ActionFailure(ActionFailure.Code.EXPIRED_SESSION, ActionFailure.Retry.REFRESH_AND_REPROPOSE, "server is closing");
    }
    public boolean resumeGroundMove(Mob mob, AbilityCheckpoint checkpoint) {
        var intent = checkpoint.invocation();
        if (!intent.behaviorId().equals("dndturn:move") || checkpoint.phase() != AbilityCheckpoint.Phase.APPROACH || checkpoint.movement() == null
                || checkpoint.action() != null || checkpoint.resourceCost() != null
                || intent.capability() != ActionIntent.Capability.MOVE || intent.source().kind() != GrantEvidence.Kind.BASIC
                || intent.target().kind() != ActionIntent.TargetKind.GROUND || intent.approach() != null
                || checkpoint.release() == AbilityCheckpoint.Release.FAILED || running(mob.getUUID())) return false;
        var root = engine.pendingOperation(checkpoint.encounter(), checkpoint.operation());
        var child = engine.pendingOperation(checkpoint.encounter(), checkpoint.movement());
        var state = engine.stateView(checkpoint.encounter());
        var process = processes.find(checkpoint.operation());
        if (process == null || process.cancellationRequested() || process.release() != ProcessState.Release.HELD
                || process.terminal() != null) return false;
        if (root == null || child == null || !root.operationId().equals(child.parentId())
                || !mob.getUUID().equals(root.owner()) || !mob.getUUID().equals(state.current())
                || !intent.equals(root.intent()) || !mob.isAlive()) return false;
        validate(mob, intent, state);
        var target = targetCell(mob, intent);
        var route = path(mob, intent, state, target);
        if (route.isEmpty() || !route.getLast().equals(child.targetCell())) return false;
        var execution = new Execution(root, route, target, "", mob.position(), instance(mob));
        execution.executionSteps = checkpoint.executionSteps();
        execution.startedAt = evidence.planClock();
        execution.endpoint = new java.lang.ref.WeakReference<>(mob);
        execution.movement = child.operationId();
        if (!movement.resumeMobMovement(mob, child.operationId(), route.getLast())) return false;
        executions.put(mob.getUUID(), execution);
        return true;
    }

    public void prepareShutdown() {
        if (!server.isSameThread()) throw new IllegalStateException("shutdown requires server thread");
        closing = true;
        selections.clear(); containers.clear();
        RuntimeException failure = null;
        for (var execution : List.copyOf(executions.values())) {
            try {
                // Sampling must not advance the resumable phase, even if checkpointing fails.
                captureFinalObservation(resolve(execution.root.owner()), execution);
                checkpoint(execution);
            }
            catch (RuntimeException error) { if (failure == null) failure = error; else failure.addSuppressed(error); }
        }
        if (failure != null) throw failure;
    }
    public void shutdown() {
        if (!server.isSameThread()) throw new IllegalStateException("shutdown requires server thread");
        closing = true;
        var pending = new LinkedHashSet<>(executions.values()); pending.addAll(releaseFaults.values());
        RuntimeException failure = null;
        try {
            for (var execution : pending) {
                try {
                    var owner = resolve(execution.root.owner());
                    if (owner instanceof Mob && execution.phase == AbilityCheckpoint.Phase.APPROACH
                            && execution.movement != null && execution.root.intent().behaviorId().equals("dndturn:move")
                            && execution.root.intent().source().kind() == GrantEvidence.Kind.BASIC
                            && movement.hasMobMoveLease(owner.getUUID()) && !processes.require(execution.root.operationId()).cancellationRequested()) {
                        movement.suspendMobMovement(owner.getUUID(), execution.movement);
                        checkpoint(execution);
                        continue;
                    }
                    release(owner, execution);
                    checkpoint(execution);
                    if (!execution.released) {
                        evidence.recordReleaseFailure(execution.root.operationId(), execution.releaseFailure);
                        throw execution.releaseCause == null ? new IllegalStateException(execution.releaseFailure) : execution.releaseCause;
                    }
                } catch (RuntimeException error) { if (failure == null) failure = error; else if (failure != error) failure.addSuppressed(error); }
                finally { if (execution.endpoint != null) execution.endpoint.clear(); }
            }
        } finally { executions.clear(); releaseFaults.clear(); releaseReconciliations.clear(); selections.clear(); containers.clear(); }
        if (failure != null) throw failure;
    }

}
