import com.modellite.ModelLiteMod;
import net.minecraft.client.model.ModelBase;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.util.math.Vec3d;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 离线验证合并算法: 合成模型 + 已知变换, 检查 bake 位置 / 枢轴保留 / 自愈 / 还原。 */
public class TestMerge {

    static class TestModel extends ModelBase {
        public ModelRenderer body;      // 根, 动画(角度变化)
        public ModelRenderer shoulder;  // 静态旋转枢轴 angX=0.3
        public ModelRenderer upperLeg;  // 静态恒等枢轴(会被消除)
        public ModelRenderer elbow;     // 静态旋转枢轴 angY=0.2
        public ModelRenderer lowerLeg;  // 静态恒等枢轴(会被消除)
        public ModelRenderer wrist;     // 动画(角度变化)
        public ModelRenderer claw;      // 静态叶子 -> bake 进 wrist
        public ModelRenderer spike;     // 静态叶子 -> bake 进 body 并隐藏
    }

    static int failures = 0;

    static void check(String name, boolean ok) {
        System.out.println((ok ? "[PASS] " : "[FAIL] ") + name);
        if (!ok) failures++;
    }

    static boolean near(double a, double b) { return Math.abs(a - b) < 1e-4; }

    public static void main(String[] args) throws Exception {
        TestModel m = new TestModel();
        m.body = new ModelRenderer(m, 0, 0);
        m.body.addBox(-4f, 0f, -4f, 8, 8, 8, 0f);
        m.spike = new ModelRenderer(m, 0, 0);
        m.spike.addBox(-1f, 8f, -1f, 2, 2, 2, 0f);
        m.body.addChild(m.spike);
        m.shoulder = new ModelRenderer(m, 0, 0);
        m.shoulder.setRotationPoint(0, 8, 0);
        m.shoulder.addBox(-1f, 0f, -1f, 2, 2, 2, 0f);
        m.shoulder.rotateAngleX = 0.3f;
        m.body.addChild(m.shoulder);
        m.upperLeg = new ModelRenderer(m, 0, 0);
        m.upperLeg.addBox(-1f, 0f, -1f, 2, 8, 2, 0f);
        m.shoulder.addChild(m.upperLeg);
        m.elbow = new ModelRenderer(m, 0, 0);
        m.elbow.setRotationPoint(0, 8, 0);
        m.elbow.addBox(-1f, 0f, -1f, 2, 2, 2, 0f);
        m.elbow.rotateAngleY = 0.2f;
        m.upperLeg.addChild(m.elbow);
        m.lowerLeg = new ModelRenderer(m, 0, 0);
        m.lowerLeg.addBox(-1f, 0f, -1f, 2, 8, 2, 0f);
        m.elbow.addChild(m.lowerLeg);
        m.wrist = new ModelRenderer(m, 0, 0);
        m.wrist.setRotationPoint(0, 8, 0);
        m.wrist.addBox(-1f, 0f, -1f, 2, 2, 2, 0f);
        m.lowerLeg.addChild(m.wrist);
        m.claw = new ModelRenderer(m, 0, 0);
        m.claw.addBox(-1f, 0f, -1f, 2, 2, 2, 0f);
        m.wrist.addChild(m.claw);

        // 启动 mod 的字段解析 (SRG 失败 -> 映射名兜底, dev 环境可用)
        Object mod = new ModelLiteMod();
        Method resolve = ModelLiteMod.class.getDeclaredMethod("resolveFields");
        resolve.setAccessible(true);
        resolve.invoke(mod);

        Class<?> rsClass = Class.forName("com.modellite.ModelLiteMod$RState");
        java.lang.reflect.Constructor<?> rsCtor = rsClass.getDeclaredConstructor();
        rsCtor.setAccessible(true);
        Object state = rsCtor.newInstance();

        Method collect = ModelLiteMod.class.getDeclaredMethod("collectParts", Object.class, rsClass);
        collect.setAccessible(true);
        collect.invoke(mod, m, state);

        Method mergeTick = ModelLiteMod.class.getDeclaredMethod("mergeTick", Object.class, rsClass);
        mergeTick.setAccessible(true);

        Field ma = ModelLiteMod.class.getDeclaredField("mergeAnnounced");
        ma.setAccessible(true);
        ma.set(mod, true);   // 跳过 chat

        // 观察期: body/wrist 角度变化(动画), 其余不动
        // v1.5.0 起 mergeTick 按渲染帧去重, 测试里手动推进 clientFrame 模拟每帧
        Field clientFrameF = ModelLiteMod.class.getDeclaredField("clientFrame");
        clientFrameF.setAccessible(true);
        Field minPartsF = ModelLiteMod.class.getDeclaredField("MIN_MERGE_PARTS");
        minPartsF.setAccessible(true);
        minPartsF.setInt(null, 0);   // 测试模型只有 8 个部件, 关闭小模型闸门

        for (int i = 0; i < 61; i++) {
            m.body.rotateAngleY = i * 0.01f;
            m.wrist.rotateAngleX = (i % 7) * 0.1f;
            clientFrameF.setInt(mod, i);
            mergeTick.invoke(mod, "dummy-renderer", state);
        }
        // 第 62 帧 -> doMerge
        m.body.rotateAngleY = 0.61f;
        m.wrist.rotateAngleX = 0.2f;
        clientFrameF.setInt(mod, 61);
        mergeTick.invoke(mod, "dummy-renderer", state);

        System.out.println("--- 合并后 ---");
        check("spike 隐藏 (无渲染后代)", !m.spike.showModel);
        check("claw 隐藏 (盒子已并入 wrist)", !m.claw.showModel);
        check("shoulder 保留为空枢轴 (有渲染后代)", m.shoulder.showModel);
        check("elbow 保留为空枢轴", m.elbow.showModel);
        check("wrist 可见 (动画锚点)", m.wrist.showModel);
        check("body 可见 (动画锚点)", m.body.showModel);

        // 消除: upperLeg 并入 shoulder, lowerLeg 并入 elbow
        check("upperLeg 从 shoulder 摘除", !m.shoulder.childModels.contains(m.upperLeg));
        check("elbow 重新挂在 shoulder 下", m.shoulder.childModels.contains(m.elbow));
        check("lowerLeg 从 elbow 摘除", !m.elbow.childModels.contains(m.lowerLeg));
        check("wrist 重新挂在 elbow 下", m.elbow.childModels.contains(m.wrist));

        // 盒子归属
        check("body.cubeList = 1(自身)+1(spike)+1(shoulder)+1(elbow)+1(upperLeg)+1(lowerLeg) = 6",
                m.body.cubeList.size() == 6);
        check("wrist.cubeList = 1(自身)+1(claw) = 2", m.wrist.cubeList.size() == 2);

        // 位置验证: upperLeg 盒子顶点0 (-1,0,-1) -> Rx(0.3)*v + (0,8,0)
        double[] p = vert0(m.body.cubeList, -1f);
        double c03 = Math.cos(0.3), s03 = Math.sin(0.3);
        // v=(-1,0,-1): y' = c03*0 - s03*(-1) = s03; z' = s03*0 + c03*(-1) = -c03
        check("upperLeg 顶点0 x=-1", near(p[0], -1));
        check("upperLeg 顶点0 y=8+sin(0.3)", near(p[1], 8 + s03));
        check("upperLeg 顶点0 z=-cos(0.3)", near(p[2], -c03));

        // body 中每个盒子逐一验两种预期之一 (upper / lower 腿)
        int okCount = 0;
        for (Object b : (List<?>) m.body.cubeList) {
            double[] v0 = vert0Box(b);
            boolean upper = near(v0[0], -1) && near(v0[1], 8 + s03) && near(v0[2], -c03);
            double c02 = Math.cos(0.2), s02 = Math.sin(0.2);
            // Ry(0.2)*(-1,0,-1) = (-c02-s02, 0, s02-c02); + (0,8,0); 再 Rx(0.3)
            double x1 = -c02 - s02, y1 = 8, z1 = s02 - c02;
            double y2 = c03 * y1 - s03 * z1, z2 = s03 * y1 + c03 * z1;
            boolean lower = near(v0[0], x1) && near(v0[1], y2 + 8) && near(v0[2], z2);
            if (upper || lower) okCount++;
        }
        check("body 中找到 upper/lower 腿的变换后盒子 (>=2)", okCount >= 2);

        // --- 自愈: 改 shoulder 角度 -> un-bake ---
        m.shoulder.rotateAngleX = 0.6f;
        Method selfHeal = ModelLiteMod.class.getDeclaredMethod("selfHeal", rsClass);
        selfHeal.setAccessible(true);
        selfHeal.invoke(mod, state);
        System.out.println("--- 自愈后 ---");
        check("shoulder 盒子回到自身 cubeList", m.shoulder.cubeList.size() == 1);
        double[] r0 = vert0Box(m.shoulder.cubeList.get(0));
        check("shoulder 盒子顶点0 还原 (-1,0,-1)", near(r0[0], -1) && near(r0[1], 0) && near(r0[2], -1));
        check("elbow 盒子也还原 (链上受影响)", m.elbow.cubeList.size() == 1);

        // --- 全量还原 ---
        Method restore = ModelLiteMod.class.getDeclaredMethod("restoreMerge", rsClass);
        restore.setAccessible(true);
        restore.invoke(mod, state);
        System.out.println("--- 全量还原后 ---");
        check("spike 重新可见", m.spike.showModel);
        check("shoulder 子模型恢复 (upperLeg 回到 shoulder 下)", m.shoulder.childModels.contains(m.upperLeg));
        check("elbow 回到 upperLeg 下", m.upperLeg.childModels.contains(m.elbow));
        double[] f0 = vert0Box(m.upperLeg.cubeList.get(0));
        check("upperLeg 盒子顶点0 还原 (-1,0,-1)", near(f0[0], -1) && near(f0[1], 0) && near(f0[2], -1));

        // --- v1.10.0 通用自动兼容: 非 SRP 模组实体的 billboard 资格判定 ---
        System.out.println("--- 通用 billboard 资格 ---");
        Method isVanilla = ModelLiteMod.class.getDeclaredMethod("isVanillaEntityClass", String.class);
        isVanilla.setAccessible(true);
        check("原版实体类排除", (Boolean) isVanilla.invoke(null, "net.minecraft.entity.monster.EntityZombie"));
        check("Forge 类排除", (Boolean) isVanilla.invoke(null, "net.minecraftforge.fml.common.event.FMLPreInitializationEvent"));
        check("模组实体类放行", !(Boolean) isVanilla.invoke(null, "com.somemod.entity.EntityFoo"));

        // RenderLivingBase 的 <clinit> 会创建 GL 纹理 (离线无 GL 上下文必炸), 实例级判定无法离线测;
        // 初始化安全的部分: 静态判定 / 短路分支 / layerRenderers 字段扫描 (类字面量不触发 <clinit>)
        Method gbo = ModelLiteMod.class.getDeclaredMethod("genericBillboardOk", Object.class, Object.class);
        gbo.setAccessible(true);
        check("renderer=null 短路排除", !(Boolean) gbo.invoke(mod, null, new Object()));
        check("原版实体实例直接排除", !(Boolean) gbo.invoke(mod, "fake-renderer", new Vec3d(0, 0, 0)));
        Method scanLayers = ModelLiteMod.class.getDeclaredMethod("scanLayerRenderersField");
        scanLayers.setAccessible(true);
        Field lf = (Field) scanLayers.invoke(null);
        check("layerRenderers 字段扫描到 (List 类型)", lf != null && lf.getType() == List.class);

        // --- v1.10.1 P 键总开关: 关闭还原且不重新补丁, 开启全量重新补丁 ---
        System.out.println("--- 总开关 ---");
        Object dummyRenderer = "dummy-renderer";
        java.lang.reflect.Field statesF = ModelLiteMod.class.getDeclaredField("states");
        statesF.setAccessible(true);
        Map<Object, Object> statesMap = (Map<Object, Object>) statesF.get(mod);
        Object st2 = rsCtor.newInstance();
        statesMap.put(dummyRenderer, st2);
        java.lang.reflect.Field prF = ModelLiteMod.class.getDeclaredField("patchedRenderers");
        prF.setAccessible(true);
        ((Set) prF.get(mod)).add(dummyRenderer);
        Field patchedF = rsClass.getDeclaredField("patched");
        patchedF.setAccessible(true);
        patchedF.set(st2, true);   // 模拟已补丁
        Field meF = ModelLiteMod.class.getDeclaredField("modEnabled");
        meF.setAccessible(true);
        Method setEnabled = ModelLiteMod.class.getDeclaredMethod("setEnabled", boolean.class);
        setEnabled.setAccessible(true);
        setEnabled.invoke(mod, false);
        check("总开关关闭: modEnabled=false", !meF.getBoolean(mod));
        check("总开关关闭: 渲染器只还原不重新补丁", !(Boolean) patchedF.get(st2));
        setEnabled.invoke(mod, true);
        check("总开关开启: modEnabled=true", meF.getBoolean(mod));
        check("总开关开启: 渲染器全量重新补丁", (Boolean) patchedF.get(st2));

        System.out.println(failures == 0 ? "=== 全部通过 ===" : "=== 失败 " + failures + " 项 ===");
        if (failures > 0) System.exit(1);
    }

    /** 在 cubeList 里找顶点0 x == targetX 的盒子, 返回其顶点0 世界坐标。 */
    static double[] vert0(List<?> cubes, float targetX) throws Exception {
        for (Object b : cubes) {
            double[] v = vert0Box(b);
            if (near(v[0], targetX)) return v;
        }
        return new double[]{Double.NaN, Double.NaN, Double.NaN};
    }

    static Field boxVerts, vertVec;

    static double[] vert0Box(Object box) throws Exception {
        if (boxVerts == null) {
            boxVerts = Class.forName("net.minecraft.client.model.ModelBox").getDeclaredField("vertexPositions");
            boxVerts.setAccessible(true);
            vertVec = Class.forName("net.minecraft.client.model.PositionTextureVertex").getDeclaredField("vector3D");
            vertVec.setAccessible(true);
        }
        Object[] verts = (Object[]) boxVerts.get(box);
        Vec3d v = (Vec3d) vertVec.get(verts[0]);
        return new double[]{v.x, v.y, v.z};
    }
}
