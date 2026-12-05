package cc.sighs.twclassical.dice.client;

import cc.sighs.twclassical.dice.DicePedestal;
import cc.sighs.twclassical.dice.DicePedestalEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

public final class DicePedestalRenderer implements BlockEntityRenderer<DicePedestalEntity, DicePedestalRenderer.State> {
    private static final Identifier TEXTURE = Identifier.fromNamespaceAndPath("twclassical", "textures/entity/d20.png");
    private static final Identifier GOLD = Identifier.fromNamespaceAndPath("twclassical", "textures/entity/d20_gold.png");
    private static final float HALF_EDGE = 4.5F;
    private static final float LONG_COORDINATE = HALF_EDGE * (1.0F + (float) Math.sqrt(5)) / 2.0F;
    private static final float FACE_HEIGHT = HALF_EDGE * (float) Math.sqrt(3);
    private static final float UV_FACE_HEIGHT = 32.0F * (float) Math.sqrt(3) / 2.0F;

    // One UV texel per model pixel along both axes of an equilateral face.
    private static final Vector3f[] VERTICES = {
        new Vector3f(0, -HALF_EDGE, -LONG_COORDINATE),
        new Vector3f(-HALF_EDGE, -LONG_COORDINATE, 0),
        new Vector3f(-LONG_COORDINATE, 0, -HALF_EDGE),
        new Vector3f(0, -HALF_EDGE, LONG_COORDINATE),
        new Vector3f(-HALF_EDGE, LONG_COORDINATE, 0),
        new Vector3f(LONG_COORDINATE, 0, -HALF_EDGE),
        new Vector3f(0, HALF_EDGE, -LONG_COORDINATE),
        new Vector3f(HALF_EDGE, -LONG_COORDINATE, 0),
        new Vector3f(-LONG_COORDINATE, 0, HALF_EDGE),
        new Vector3f(0, HALF_EDGE, LONG_COORDINATE),
        new Vector3f(HALF_EDGE, LONG_COORDINATE, 0),
        new Vector3f(LONG_COORDINATE, 0, HALF_EDGE)
    };
    private static final Face[] FACES = {
        new Face(0, 1, 2, 0, 0),
        new Face(0, 7, 1, 32, 0),
        new Face(0, 2, 6, 64, 0),
        new Face(0, 6, 5, 96, 0),
        new Face(0, 5, 7, 128, 0),
        new Face(1, 8, 2, 0, 32),
        new Face(1, 7, 3, 32, 32),
        new Face(1, 3, 8, 64, 32),
        new Face(2, 4, 6, 96, 32),
        new Face(2, 8, 4, 128, 32),
        new Face(3, 7, 11, 0, 64),
        new Face(3, 9, 8, 32, 64),
        new Face(3, 11, 9, 64, 64),
        new Face(4, 10, 6, 96, 64),
        new Face(4, 8, 9, 128, 64),
        new Face(4, 9, 10, 0, 96),
        new Face(5, 6, 10, 32, 96),
        new Face(5, 11, 7, 64, 96),
        new Face(5, 10, 11, 96, 96),
        new Face(9, 11, 10, 128, 96)
    };
    private static final Quaternionf ORIENTATION = faceUp(FACES[19]);

    private static Quaternionf faceUp(Face face) {
        Vector3f normal = face.normal;
        Quaternionf tilt = new Quaternionf().rotationTo(normal.x, normal.y, normal.z, 0, 1, 0);
        Vector3f tip = new Vector3f(face.a).sub(new Vector3f(face.b).add(face.c).mul(0.5F)).rotate(tilt);
        float yaw = (float) Math.atan2(tip.x, -tip.z);
        return new Quaternionf().rotationY(yaw).mul(tilt);
    }

    public static void register(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(DicePedestal.ENTITY.get(), DicePedestalRenderer::new);
    }

    private DicePedestalRenderer(BlockEntityRendererProvider.Context context) {}

    @Override
    public State createRenderState() {
        return new State();
    }

    @Override
    public void extractRenderState(DicePedestalEntity entity, State state, float partialTick, Vec3 cameraPosition,
        ModelFeatureRenderer.@Nullable CrumblingOverlay crumbling) {
        BlockEntityRenderer.super.extractRenderState(entity, state, partialTick, cameraPosition, crumbling);
        var player = Minecraft.getInstance().player;
        state.glowing = player != null && player.position().closerThan(Vec3.atCenterOf(entity.getBlockPos()), 3.0);
    }

    @Override
    public void submit(State state, PoseStack poses, SubmitNodeCollector collector, CameraRenderState camera) {
        poses.pushPose();
        poses.translate(0.5F, 9.1F / 16.0F, 0.5F);
        poses.mulPose(ORIENTATION);
        int light = state.lightCoords;
        collector.submitCustomGeometry(poses, RenderTypes.entitySolid(TEXTURE), (pose, buffer) -> draw(pose, buffer, light));
        if (state.glowing) {
            collector.order(1).submitCustomGeometry(poses, RenderTypes.eyes(GOLD), (pose, buffer) -> draw(pose, buffer, light));
        }
        poses.popPose();
    }

    private static void draw(PoseStack.Pose pose, VertexConsumer buffer, int light) {
        for (Face face : FACES) {
            float tip = face.v + 1.25F;
            float base = tip + UV_FACE_HEIGHT;
            vertex(pose, buffer, light, face.normal, face.a, face.u + 16.0F, tip);
            vertex(pose, buffer, light, face.normal, face.b, face.u + 2, base);
            vertex(pose, buffer, light, face.normal, face.c, face.u + 30, base);
            // The entity render type batches quads. Repeating the last vertex makes the second triangle degenerate.
            vertex(pose, buffer, light, face.normal, face.c, face.u + 30, base);
        }
    }

    private static void vertex(PoseStack.Pose pose, VertexConsumer buffer, int light, Vector3f normal, Vector3f point, float u, float v) {
        buffer.addVertex(pose, point.x / 16, point.y / 16, point.z / 16)
            .setColor(-1)
            .setUv(u / 160.0F, v / 128.0F)
            .setOverlay(OverlayTexture.NO_OVERLAY)
            .setLight(light)
            .setNormal(pose, normal.x, normal.y, normal.z);
    }

    public static final class State extends BlockEntityRenderState {
        private boolean glowing;
    }

    private static final class Face {
        private final Vector3f a;
        private final Vector3f b;
        private final Vector3f c;
        private final int u;
        private final int v;
        private final Vector3f normal;

        private Face(int first, int second, int third, int u, int v) {
            a = VERTICES[first];
            b = VERTICES[second];
            c = VERTICES[third];
            this.u = u;
            this.v = v;
            normal = new Vector3f(b).sub(a).cross(new Vector3f(c).sub(a)).normalize();
        }
    }
}
