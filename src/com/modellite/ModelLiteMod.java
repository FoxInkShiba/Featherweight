package com.modellite;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.client.model.ModelBase;
import net.minecraft.client.model.ModelRenderer;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.Vec3d;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.config.Configuration;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.relauncher.Side;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;

/**
 * Model Lite - 通用实体模型渲染降负 mod (1.12.2)。
 *
 * 三种降负手段 + 贴图化:
 *  1. 尺寸/树形剔除 (O 键循环 mode 0-6): 隐藏关节/小盒部件 + 按树高度从末梢砍枝。
 *     0=关闭 | 1=仅关节(视觉无变化) | 2=小件+叶子 | 3=末梢缩短 | 4=四肢残 | 5=仅躯干 | 6=全隐藏
 *     末梢砍(height<=K)天然分支安全, 不产生悬空断肢。
 *  2. 距离 LOD (config: lodEnabled): 远距离实体额外隐藏小部件 (同样子树安全)。
 *  3. 模型合并 (Shift+O, 默认关): 观察 N 帧找出从不动画的静态部件, 把静态子树的盒子
 *     经常量变换组合后并入锚点(动画部件/根)的 display list, 恒等/纯平移静态枢轴
 *     直接折叠消除。视觉零变化, 部件数 -50%~-99%。每帧渲染前自检: 静态部件
 *     一旦角度变化立即还原 (自愈), 攻击动画等晚出现的动画不会永久冻结。
 *     自愈/观察按渲染器每帧一次(模型共享), 无分配; 部件数 <50 的模型自动跳过并
 *     改用尺寸剔除。注意: 合并不减少几何体, 只省每部件矩阵/调用开销, 收益上限约 10-25%。
 *  4. Billboard (Ctrl+O 距离 / Ctrl+Shift+O 质量): 超距实体取消原渲染, 改画一张
 *     面向相机(含俯仰)、预先烘焙 N 个朝向差分贴图的 quad (光标亮度用 lightmap, 受击红闪保留)。
 *     质量 0=隐形 1=纯色块 2=纯色剪影 3/4/5/6=静态 1/2/4/8 视角 7=4视角/2s 8=8视角/逐tick;
 *     6 档起附加顶/底视图采样 (|pitch|>45° 切换, 带滚转对齐)。烘焙分辨率自适应 (16px/block,
 *     128..512), 大模型细部不再丢失。衍生种虚影 (clone 实体/影子第二遍) 画半透明放大 quad 区分。
 *     与剔除/合并共存: 近处真模型走剔除/合并, 远处 billboard 替代全部几何。
 *     1.9.2: 空剪影改为短冷却重试 (瞬态空测量不再把实体永久变没/烘出 -1m 垃圾 quad);
 *     动态档剪影按 3 个动画相位取并集 (触须摆幅不再超出窗口被裁); 剪影小于碰撞箱时回退
 *     碰撞箱窗口 (防烘焙放大成碎片); 伴随模型烘焙前清深度 (花蕊不再被柱体自身几何挡住);
 *     RenderCosmical 第二次 Pre 不再取消 (受击虚影叠加层恢复显示)。
 *  5. 通用自动兼容 (v1.10.0, v1.11.0 扩展): billboard 不再限于 SRP 前缀 —— RenderLivingBase
 *     渲染器 + ModelBase 主模型的实体自动走同一套 billboard 管线。allEntities=true (默认) 时
 *     剔除/LOD/合并/billboard 覆盖包括原版生物在内的所有实体 (玩家除外); false 时回到白名单
 *     模式 (仅 enabledPrefixes, 且原版实体与有层渲染器不参与 billboard —— 手持物/盔甲等层
 *     不参与烘焙, 距离下会从 sprite 凭空消失)。资格按渲染器缓存一次, 之后每帧零开销。
 *  总开关 (v1.10.1): P 键 = 所有功能完全开/关 —— 关闭时还原全部修改 (含伴随实体隐身),
 *  释放烘焙贴图, 原版渲染恢复; 开启时全量重新补丁。
 *
 * mode: 0=不启用 | 1=仅 alwaysHideParts | 2=小件+叶 | 3=末梢缩短 | 4=四肢残 | 5=仅躯干 | 6=全部隐藏
 * 所有原版字段访问走 SRG 反射(映射名兜底), SRG 名已用 forge 去混淆数据逐一核对。
 * GlStateManager 有 Java 侧状态缓存, 所有状态修改必须走反射入口 (G_*), 裸 GL11 只用于
 * 无缓存的操作 (立即模式顶点/矩阵/读回/拷贝)。
 */
@Mod(modid = "modellite", name = "Featherweight", version = "1.0", acceptedMinecraftVersions = "[1.12.2]",
        clientSideOnly = true)
public class ModelLiteMod {

    // ================= 配置 =================
    private int mode = 1;
    /** 总开关 (P 键): false = 所有功能停用, 原版渲染完全恢复。 */
    private boolean modEnabled = true;
    private boolean clampShadow = true;
    private double maxShadow = 1.2;
    private String[] enabledPrefixes = {"com.dhanantry.scapeandrunparasites"};
    private String[] neverHide = {"teeth", "tooth", "eye", "spike", "spine", "horn", "claw", "talon", "headwear"};
    private String[] alwaysHide = {"jointdont", "joint", "jd"};
    private boolean lodEnabled = true;
    private double lodDistance = 32;
    private double lodHysteresis = 8;
    private int lodKeepMinDim = 8;
    private boolean mergeMode = false;   // 默认关: 合并收益上限 ~10-25% (不减几何体), 按需 Shift+O 开
    private int observeFrames = 60;

    // billboard (Ctrl+O 距离 / Ctrl+Shift+O 质量)
    private double billboardDistance = 4;    // 0=关闭; 超过该距离的实体渲染为面向玩家的贴图
    private int billboardQuality = 10;       // 0=隐形 1=纯色块 2=纯色剪影 3/4/5/6=静态 1/2/4/8 视角 7=4视角/2s 8=8视角/5tick 9=8视角/1tick 10=8视角/1tick 高清(2x分辨率)
    private int billboardVramMb = 256;       // billboard sprite 显存预算 (MB): 超出时 LRU 淘汰 60s 未画的套装
    /** v1.11.0: 剔除/LOD/合并/billboard 覆盖所有实体 (含原版生物与全部模组);
     *  false = 仅 enabledPrefixes 白名单 (原版实体与有层渲染器不参与 billboard)。 */
    private boolean allEntities = true;

    // RenderCosmical.doRenderCosmical 的第二次 RenderLivingEvent.Pre (受击虚影叠加层) 去重:
    // 同一实体同一渲染帧的第二次 Pre 不再取消 -> 原版 shadowDamageR 半透明叠加层正常显示
    private Object lastPreEntity;
    private int lastPreFrame = -1;
    private boolean lastPreDrawn;

    private static final int BB_RES = 128;
    private static final int BB_RES_MAX = 1024;   // 全局 FBO 尺寸上限 (自适应分辨率烘焙用; q10 需要超过 512)

    /** 自适应烘焙分辨率: ~16px/block (1 模型像素 ≈ 1 烘焙像素), 128..1024; q10 用 32px/block (256..1024)。
     *  调度柱这类 12m 大模型在固定 128² 下 1px 细部 (花蕊) 不到 1 像素, 会从 billboard 里消失。 */
    private int bakeRes(float quadSize) {
        boolean hd = billboardQuality >= 10;
        int r = (int) Math.ceil(quadSize * (hd ? 32f : 16f) / 16f) * 16;
        int min = hd ? 256 : BB_RES;
        return r < min ? min : Math.min(r, BB_RES_MAX);
    }
    /** billboard 距离档: 0=始终启用, 2..128=超距启用, -1=不启用。 */
    private static final double[] BB_DIST_LADDER = {0, 2, 4, 8, 16, 32, 64, 128, -1};
    private static final ResourceLocation LIGHTMAP_RL = new ResourceLocation("textures/environment/light.png");

    /** 部件数低于该值的模型不做合并 (收益 < 开销), 直接改用尺寸剔除。 */
    private static int MIN_MERGE_PARTS = 50;
    /** 渲染帧计数 (RenderTickEvent START), 用于观察/自愈按渲染器每帧去重。 */
    private int clientFrame = 0;

    private Configuration cfg;
    private KeyBinding keyMode, keyLod;
    private PrintWriter logw;
    private File bakeDumpDir;   // 烘焙诊断 PNG 输出目录
    private static final boolean DEBUG_BAKE_DUMP = false;   // 烘焙诊断 PNG (已定位雾问题, 关闭以免首烘卡顿)
    private boolean mergeAnnounced = false;
    private boolean debugLog = false;   // DEBUG 级日志 (每套装/每渲染器明细) 默认关, 防刷屏

    // ================= 原版字段缓存 (SRG 名, 一次性解析) =================
    private static boolean fieldsReady = false;
    private static boolean glsReady = false;    // GlStateManager 反射方法就绪
    private static Object textureManager;   // Minecraft.getTextureManager() 缓存
    private static Field F_CHILDMODELS, F_CUBELIST, F_COMPILED, F_SHOWMODEL;
    private static Field F_ROTX, F_ROTY, F_ROTZ, F_OFFX, F_OFFY, F_OFFZ;
    private static Field F_ROTPX, F_ROTPY, F_ROTPZ;
    private static Field F_BOXVERTS, F_BOXQUADS, F_QUADVERTS, F_VERTVEC;
    private static Field V3X, V3Y, V3Z;   // Vec3d.x/y/z (SRG)
    // billboard 用的 Entity/EntityLivingBase 字段 (SRG)
    private static Field F_ROTYAW, F_WIDTH, F_HEIGHT, F_TICKS, F_LIMBSWING, F_LIMBAMT, F_RENDERYAW, F_HEADYAW, F_PITCH, F_HURT;
    private static Field F_ISCHILD, F_ISRIDING, F_SWINGPROGRESS;   // ModelBase 共享模型状态 (烘焙前强制成年体静息态)
    // billboard 用方法
    private static Method M_BINDTEXTURE, M_GETTEXTUREMANAGER, M_MODELRENDER, M_SETROT, M_SETLIVING, M_GETBRIGHTNESS, M_ISINVISIBLE, M_PRERENDER, M_LAYERRENDER, M_HANDLEROT;
    private static Method M_I18N;   // I18n.format (func_135052_a): 聊天提示走 lang 文件 (中英), 不硬编码
    private static Method M_GETMAINHAND, M_GETOFFHAND, M_ARMORLIST, M_GETITEM;   // 装备指纹 (sprite 按装备分变体)
    // GlStateManager (有 Java 侧状态缓存, 必须走反射保持同步; 全部 static 方法)
    private static Method G_BINDTEX, G_SETACTIVETEX, G_DISABLELIGHT, G_ENABLELIGHT, G_ENABLEALPHA, G_DISABLEALPHA, G_ALPHAFUNC,
            G_DISABLEBLEND, G_ENABLEBLEND, G_DISABLECULL, G_ENABLECULL, G_ENABLETEX2D, G_DISABLETEX2D, G_COLOR, G_CLEARCOLOR,
            G_ENABLEDEPTH, G_PUSHMATRIX, G_POPMATRIX, G_DISABLEFOG, G_ENABLEFOG, G_DEPTHMASK,
            G_BLENDFUNC, G_COLORMASK;
    // 衍生种虚影 (EntityPCosmical, SRP 类不混淆)
    private static Method M_GETCLONEC;
    private static Method M_GETSHADOWSTATUS;   // EntityPCosmical.getShadowStatus: true=虚影附身在本体上 (原版叠加层的开关)
    private static Field F_SHADOWR;
    // 伴随部件实体 (EntityBodyModel —— 4 阶调度柱花蕊等, 普通 Render 不发 RenderLivingEvent)
    private static Class<?> C_BODYMODEL;
    private static Field F_BODY_PARENT, F_WORLD, F_ISDEAD;
    private static Field F_BM_RENDERYAW, F_BM_HEADYAW, F_BM_LIMBSWING, F_BM_LIMBAMT, F_BM_HURT;   // EntityBodyModel 自带姿态字段
    private static Method M_GETRENDEROBJ, M_SETINVISIBLE, M_GETBOUNDS, M_GROW, M_ENTITIESIN, M_GETRENDERMANAGER;
    private static Method M_BODYSKIN;   // EntityBodyModel.getSkin (SRP 自有方法, 不混淆) -> 伴随模型按皮肤匹配
    private static Object renderManagerObj;   // Minecraft.getRenderManager() 缓存
    // 伴随列表按【实体】缓存: entity -> {List<{comp, renderer}>, 上次扫描帧}。
    // 渲染器被同类所有实体共享 (所有调度柱共用一个 RenderDodSIV), 挂在 RState 上会让
    // 第二根柱子的花蕊永远扫不到 (列表非空不再扫) —— 它们保持 3D 原版渲染 (掉帧主因),
    // 而第一根柱子的花蕊反被第二根柱子的 billboard 状态误控隐身。
    private static final java.util.IdentityHashMap<Object, Object[]> compCache = new IdentityHashMap<>();
    /** 每个伴随实体自己的 billboard 状态 (v1.11.0)。渲染器共享状态绝不能按伴随过滤 allModels:
     *  帧末延迟重烘 (bbQueue) 会拿到「最后过滤完的模型」—— 表现为远古惧魔的 billboard 上出现
     *  调度柱花蕊 (古系触手/花蕊共用 RenderEntityBodyModel)。且伴随各自几何不同 (花蕊 1-2 格
     *  vs 底座/触手), bbSets/bbSize 也必须按实体独立。 */
    private static final java.util.IdentityHashMap<Object, RState> compStates = new IdentityHashMap<>();
    /** 已记过 "attached" 日志的伴随实体 (每 20 帧重扫, 不去重会刷屏)。 */
    private static final java.util.Set<Object> compAttachLogged = java.util.Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());

    private void resolveFields() {
        if (fieldsReady) return;
        try {
            Class<?> mr = Class.forName("net.minecraft.client.model.ModelRenderer");
            F_CHILDMODELS = field(mr, "field_78805_m", "childModels");
            F_CUBELIST    = field(mr, "field_78804_l", "cubeList");
            F_COMPILED    = field(mr, "field_78812_q", "compiled");
            F_SHOWMODEL   = field(mr, "field_78806_j", "showModel");
            F_ROTX        = field(mr, "field_78795_f", "rotateAngleX");
            F_ROTY        = field(mr, "field_78796_g", "rotateAngleY");
            F_ROTZ        = field(mr, "field_78808_h", "rotateAngleZ");
            F_OFFX        = field(mr, "field_82906_o", "offsetX");
            F_OFFY        = field(mr, "field_82908_p", "offsetY");
            F_OFFZ        = field(mr, "field_82907_q", "offsetZ");
            F_ROTPX       = field(mr, "field_78800_c", "rotationPointX");
            F_ROTPY       = field(mr, "field_78797_d", "rotationPointY");
            F_ROTPZ       = field(mr, "field_78798_e", "rotationPointZ");
            Class<?> mb = Class.forName("net.minecraft.client.model.ModelBox");
            F_BOXVERTS    = field(mb, "field_78253_h", "vertexPositions");
            F_BOXQUADS    = field(mb, "field_78254_i", "quadList");
            Class<?> tq = Class.forName("net.minecraft.client.model.TexturedQuad");
            F_QUADVERTS   = field(tq, "field_78239_a", "vertexPositions");
            Class<?> ptv = Class.forName("net.minecraft.client.model.PositionTextureVertex");
            F_VERTVEC     = field(ptv, "field_78243_a", "vector3D");
            Class<?> v3 = Class.forName("net.minecraft.util.math.Vec3d");
            V3X = field(v3, "field_72450_a", "x");
            V3Y = field(v3, "field_72448_b", "y");
            V3Z = field(v3, "field_72449_c", "z");
            Class<?> ent = Class.forName("net.minecraft.entity.Entity");
            Class<?> elb = Class.forName("net.minecraft.entity.EntityLivingBase");
            F_ROTYAW    = field(ent, "field_70177_z", "rotationYaw");
            F_WIDTH     = field(ent, "field_70130_N", "width");
            F_HEIGHT    = field(ent, "field_70131_O", "height");
            F_TICKS     = field(ent, "field_70173_aa", "ticksExisted");
            F_LIMBAMT   = field(elb, "field_70721_aZ", "limbSwingAmount");
            F_LIMBSWING = field(elb, "field_184619_aG", "limbSwing");
            F_RENDERYAW = field(elb, "field_70761_aq", "renderYawOffset");
            F_HEADYAW   = field(elb, "field_70759_as", "rotationYawHead");
            F_PITCH     = field(ent, "field_70125_A", "rotationPitch");
            F_HURT      = field(elb, "field_70737_aN", "hurtTime");
            Class<?> mbcls = Class.forName("net.minecraft.client.model.ModelBase");
            F_ISCHILD       = field(mbcls, "field_78091_s", "isChild");
            F_ISRIDING      = field(mbcls, "field_78093_q", "isRiding");
            F_SWINGPROGRESS = field(mbcls, "field_78095_p", "swingProgress");
            M_BINDTEXTURE      = findMethod(Class.forName("net.minecraft.client.renderer.texture.TextureManager"), new String[]{"func_110577_a", "bindTexture"}, 1);
            M_GETTEXTUREMANAGER= findMethod(Class.forName("net.minecraft.client.Minecraft"), new String[]{"func_110434_K", "getTextureManager"}, 0);
            M_MODELRENDER      = findMethod(Class.forName("net.minecraft.client.model.ModelBase"), new String[]{"func_78088_a", "render"}, 7);
            M_SETROT           = findMethod(Class.forName("net.minecraft.client.model.ModelBase"), new String[]{"func_78087_a", "setRotationAngles"}, 7);
            M_SETLIVING        = findMethod(Class.forName("net.minecraft.client.model.ModelBase"), new String[]{"func_78086_a", "setLivingAnimations"}, 4);
            M_GETBRIGHTNESS    = findMethod(ent, new String[]{"func_70013_c", "getBrightness"}, 0);
            M_ISINVISIBLE      = findMethod(ent, new String[]{"func_82150_aj", "isInvisible"}, 0);
            M_PRERENDER        = findMethod(Class.forName("net.minecraft.client.renderer.entity.RenderLivingBase"), new String[]{"func_77041_b", "preRenderCallback"}, 2);
            M_HANDLEROT        = findMethod(Class.forName("net.minecraft.client.renderer.entity.RenderLivingBase"), new String[]{"func_77044_a", "handleRotationFloat"}, 2);
            M_LAYERRENDER      = findMethod(Class.forName("net.minecraft.client.renderer.entity.layers.LayerRenderer"), new String[]{"func_177141_a", "renderLayer"}, 8);
            M_GETMAINHAND      = findMethod(elb, new String[]{"func_184614_ca", "getHeldItemMainhand"}, 0);
            M_GETOFFHAND       = findMethod(elb, new String[]{"func_184592_cb", "getHeldItemOffhand"}, 0);
            M_ARMORLIST        = findMethod(elb, new String[]{"func_184193_aE", "getArmorInventoryList"}, 0);
            M_GETITEM          = findMethod(Class.forName("net.minecraft.item.ItemStack"), new String[]{"func_77973_b", "getItem"}, 0);
            Class<?> gsm = Class.forName("net.minecraft.client.renderer.GlStateManager");
            G_BINDTEX      = findMethod(gsm, new String[]{"func_179144_i", "bindTexture"}, 1);
            G_SETACTIVETEX = findMethod(gsm, new String[]{"func_179138_g", "setActiveTexture"}, 1);
            G_DISABLELIGHT = findMethod(gsm, new String[]{"func_179140_f", "disableLighting"}, 0);
            G_ENABLELIGHT  = findMethod(gsm, new String[]{"func_179145_e", "enableLighting"}, 0);
            G_ENABLEALPHA  = findMethod(gsm, new String[]{"func_179141_d", "enableAlpha"}, 0);
            G_ALPHAFUNC    = findMethod(gsm, new String[]{"func_179092_a", "alphaFunc"}, 2);
            G_DISABLEBLEND = findMethod(gsm, new String[]{"func_179084_k", "disableBlend"}, 0);
            G_ENABLEBLEND  = findMethod(gsm, new String[]{"func_179147_l", "enableBlend"}, 0);
            G_DISABLECULL  = findMethod(gsm, new String[]{"func_179129_p", "disableCull"}, 0);
            G_ENABLECULL   = findMethod(gsm, new String[]{"func_179089_o", "enableCull"}, 0);
            G_ENABLETEX2D  = findMethod(gsm, new String[]{"func_179098_w", "enableTexture2D"}, 0);
            G_DISABLETEX2D = findMethod(gsm, new String[]{"func_179090_x", "disableTexture2D"}, 0);
            G_DISABLEALPHA = findMethod(gsm, new String[]{"func_179118_c", "disableAlpha"}, 0);
            G_ENABLEDEPTH  = findMethod(gsm, new String[]{"func_179126_j", "enableDepth"}, 0);
            G_COLOR        = findMethodFloatParams(gsm, new String[]{"func_179131_c", "color"}, 4);
            G_CLEARCOLOR   = findMethod(gsm, new String[]{"func_179082_a", "clearColor"}, 4);
            G_PUSHMATRIX   = findMethod(gsm, new String[]{"func_179094_E", "pushMatrix"}, 0);
            G_POPMATRIX    = findMethod(gsm, new String[]{"func_179121_F", "popMatrix"}, 0);
            G_DISABLEFOG   = findMethod(gsm, new String[]{"func_179106_n", "disableFog"}, 0);
            G_ENABLEFOG    = findMethod(gsm, new String[]{"func_179127_m", "enableFog"}, 0);
            G_DEPTHMASK    = findMethod(gsm, new String[]{"func_179132_a", "depthMask"}, 1);
            G_BLENDFUNC    = findMethod(gsm, new String[]{"func_179120_a", "tryBlendFuncSeparate"}, 4);
            G_COLORMASK    = findMethod(gsm, new String[]{"func_179135_a", "colorMask"}, 4);
            glsReady = G_BINDTEX != null && G_COLOR != null && G_PUSHMATRIX != null && G_SETACTIVETEX != null;
            if (!glsReady)
                log("ERROR", "GlStateManager methods not resolved, billboard disabled");
            try {   // 衍生种虚影 (kirin/heblu): EntityPCosmical 的 clone 标记与影子透明度 (SRP 类不混淆, 直接按名取)
                Class<?> pc = Class.forName("com.dhanantry.scapeandrunparasites.entity.ai.misc.EntityPCosmical");
                M_GETCLONEC = pc.getMethod("getCloneC");
                M_GETSHADOWSTATUS = pc.getMethod("getShadowStatus");
                F_SHADOWR = pc.getField("shadowDamageR");
            } catch (Throwable t) { M_GETCLONEC = null; M_GETSHADOWSTATUS = null; F_SHADOWR = null; }
            try {   // 伴随部件实体 (4 阶调度柱花蕊等): EntityBodyModel + RenderManager 取渲染器
                C_BODYMODEL = Class.forName("com.dhanantry.scapeandrunparasites.entity.EntityBodyModel");
                Class<?> bodyCls = Class.forName("com.dhanantry.scapeandrunparasites.entity.EntityBody");
                Class<?> eb = Class.forName("net.minecraft.entity.Entity");
                F_BODY_PARENT = field(bodyCls, "parent");
                F_WORLD = field(eb, "field_70170_p", "world");
                F_ISDEAD = field(eb, "field_70128_L", "isDead");
                M_SETINVISIBLE = findMethod(eb, new String[]{"func_82142_c", "setInvisible"}, 1);
                M_GETBOUNDS = findMethod(eb, new String[]{"func_174813_aQ", "getEntityBoundingBox"}, 0);
                M_GROW = findMethod(Class.forName("net.minecraft.util.math.AxisAlignedBB"), new String[]{"func_186662_g", "grow"}, 1);
                M_ENTITIESIN = findMethod(Class.forName("net.minecraft.world.World"), new String[]{"func_72872_a", "getEntitiesWithinAABB"}, 2);
                M_GETRENDERMANAGER = findMethod(Class.forName("net.minecraft.client.Minecraft"), new String[]{"func_175598_ae", "getRenderManager"}, 0);
                M_GETRENDEROBJ = findMethod(Class.forName("net.minecraft.client.renderer.entity.RenderManager"), new String[]{"func_78713_a", "getEntityRenderObject"}, 1);
                M_BODYSKIN = findMethod(C_BODYMODEL, new String[]{"getSkin"}, 0);
                // EntityBodyModel 自带的姿态公共字段 (每 tick 从父实体拷贝; SRP 不混淆, 直接按名取):
                // 它 extends Entity 而非 EntityLivingBase, EntityLivingBase 的 limbSwing/renderYawOffset/hurtTime 读不了
                F_BM_RENDERYAW = field(C_BODYMODEL, "renderYawOffset");
                F_BM_HEADYAW   = field(C_BODYMODEL, "rotationYawHead");
                F_BM_LIMBSWING = field(C_BODYMODEL, "limbSwing");
                F_BM_LIMBAMT   = field(C_BODYMODEL, "limbSwingAmount");
                F_BM_HURT      = field(C_BODYMODEL, "hurtTime");
            } catch (Throwable t) { C_BODYMODEL = null; }
            fieldsReady = F_CHILDMODELS != null && F_CUBELIST != null && F_SHOWMODEL != null
                    && F_ROTX != null && F_ROTPX != null && F_BOXVERTS != null && F_VERTVEC != null
                    && V3X != null && V3Y != null && V3Z != null;
            if (!fieldsReady) log("ERROR", "vanilla model fields not fully resolved, merge disabled");
            if (F_ROTYAW == null || M_MODELRENDER == null || M_BINDTEXTURE == null || M_GETTEXTUREMANAGER == null)
                log("ERROR", "billboard fields/methods not fully resolved, billboard disabled");
        } catch (Throwable t) {
            log("ERROR", "resolveFields failed: " + t);
        }
    }

    // ================= 每渲染器状态 =================

    private static final class RState {
        boolean patched;
        boolean mergeFailed;
        List<Object[]> allModels = new ArrayList<>();   // {model, renderer} 对 (伴随渲染器的模型也并入, 各用各的皮肤)
        List<Object> allParts = new ArrayList<>();
        Map<Object, String> partNames = new IdentityHashMap<>();
        // 观察
        int frames;
        int lastObsFrame = -1;   // 上次观察所在的渲染帧 (去重: 同帧多实体只观察一次)
        int lastHealFrame = -1;  // 上次自愈所在的渲染帧 (模型共享, 每渲染器每帧一次即可)
        Map<Object, float[]> observe = new IdentityHashMap<>();
        Set<Object> changed = new java.util.HashSet<>();
        boolean merged;
        // 合并记录
        final List<Baked> baked = new ArrayList<>();
        final List<Eliminated> eliminated = new ArrayList<>();
        final List<Object[]> dropped = new ArrayList<>();   // {part, origShow}
        final Map<Object, float[]> rotBackup = new IdentityHashMap<>();  // part -> 原 rotPoint
        final Map<Object, Object> curParent = new IdentityHashMap<>();
        // LOD / 尺寸剔除备份
        final Map<Object, List<Object>> cubeBackup = new IdentityHashMap<>();
        final Map<Object, Boolean> showBackup = new IdentityHashMap<>();
        final Map<Object, List<Object>> lodCubeBackup = new IdentityHashMap<>();
        final Map<Object, List<LodPart>> lodCache = new IdentityHashMap<>();
        final Map<Object, List<LodPart>> lodHidden = new IdentityHashMap<>();
        final Map<Object, Boolean> lodFar = new IdentityHashMap<>();
        // billboard
        boolean billboardable;
        boolean genChecked, genOk;   // 通用通道 (其他模组实体) 资格, 每渲染器只判一次 (genericBillboardOk)
        boolean bbFailed;
        final Set<ResourceLocation> bbEmptyLogged = new java.util.HashSet<>();   // 空剪影已记过日志的皮肤 (限频, 避免每次重试刷屏)
        int bbRetryFrame = 0;        // bbFailed 冷却重试帧 (一次异常不再永久禁用 billboard)
        int bbFailStreak = 0;        // 连续异常次数 (冷却指数退避: 30s->1m->2m->4m->8m->10m 封顶, 防每 30s 重试刷日志/掉帧)
        int bbEmptyStreak = 0;       // 连续空/坏测量次数 (退避冷却: 40->80->160->320->600 帧)
        final Set<String> bbLayerFails = new java.util.HashSet<>();   // 渲染失败的层 (日志限频, 不重试)
        final Map<Long, BakedSet> bbSets = new java.util.LinkedHashMap<>();   // 每皮肤x装备一套 (key = cacheKey: 皮肤 + 装备指纹)
        Method bbTexMethod;          // renderer.getEntityTexture 缓存 (主渲染器)
        final Map<Object, Method> texMethods = new IdentityHashMap<>();   // 每渲染器 getEntityTexture 缓存 (含伴随渲染器)
        boolean compChecked, compCapable;   // 伴随扫描一次性开关 (只扫 nexus 包实体)
        boolean compMerged;                 // (保留字段) 伴随模型不再并入父实体 sprite, 改为伴随自己的 billboard
        boolean compDumpPending;            // 伴随首次烘焙导出 PNG (诊断花蕊可见性)
        List<Object[]> compFullModels;      // 伴随渲染器的全部模型备份 (allModels 按皮肤过滤前的原表)
        float bbCX, bbCY, bbCZ;      // 剪影中心 (实体坐标相对偏移, blocks)
        float bbSize = -1f;          // quad 边长 (blocks)
        float lgSize = -1f, lgCX, lgCY;   // 上次成功测量的窗口 (P 键重置/瞬态导致重测失败时沿用, 见 useLastGood)
        Field mainModelField;        // renderer.mainModel 缓存 (Lycanites RenderCreature 等每帧按实体亚种换 mainModel)
        Object patchedMain;          // 补丁时记录的 mainModel (与每帧 fresh 读比较 => modelSwaps)
        java.util.Set<Object> patchedModels;   // 已打剔除补丁的模型实例 (换模型渲染器: 每个新实例补一次)
        boolean modelSwaps;          // true = 该渲染器会换 mainModel (烘焙必须用 fresh 读到的模型)
        int[] skinSwitchSkin;        // 多静态模型渲染器 (RenderTendril/RenderBiomass): getSkin() -> 模型
        Field[] skinSwitchField;     // 与 skinSwitchSkin 平行; null = 无切换 (烘全部模型)
        Method skinMethod;           // entity.getSkin() 缓存 (SRP 自有方法, 不混淆)
    }

    /** 同一渲染器按皮肤各烘一套: SRP 的 getEntityTexture 按实体 getSkin() 在多张贴图间切换,
     *  共享一套会让同类实体全部顶第一只的皮肤。剪影/中心按渲染器共享 (几何相同)。 */
    private static final class BakedSet {
        final ResourceLocation skin;
        final long cacheKey;     // bbSets 的键 (皮肤 hash + 装备指纹), 刷新时校验实体与变体一致
        final int[] tex;          // 每视角一张 (纯色档只有 1 张; vertical 时末尾 2 张是顶/底视图)
        final int flatKind;       // 0=普通视角贴图, 1=纯色块, 2=纯色剪影 (与观察方向无关)
        final boolean vertical;   // true = 末尾附加顶视图 (+90°) 和底视图 (-90°)
        final int res;            // 烘焙分辨率 (自适应)
        boolean translucent;      // sprite 含中间 alpha (半透明身体/史莱姆等) -> 绘制时才开混合
        final float quadW, quadH;      // quad 半宽/半高 (blocks)
        final float offX, offY, offZ;  // quad 中心相对实体渲染坐标的偏移
        long lastDrawFrame;       // 最近被绘制的渲染帧 (动态刷新只覆盖活跃皮肤)
        long lastDrawMs = System.currentTimeMillis();   // 最近被绘制的墙钟时刻 (LRU 淘汰用, 帧率无关)
        long nextRefreshMs;       // 动态档: 该皮肤下次刷新一帧视角的时刻 (按皮肤独立计时, 天然去重同帧多实体)
        int rrCursor;             // 动态档: 视角轮转游标
        final long bornMs = System.currentTimeMillis();   // 烘焙时刻 (动态档周期性整套重测的依据, 见 RE_MEASURE_MS)
        final long vramBytes;     // 显存占用估算 (tex.length × res² × 4, RGBA8 无 mipmap)
        boolean provisional;      // true = 即时碰撞箱窗口套装 (等待异步精测替换; 不参与动态刷新)
        long bakedMask;           // 已烘焙视角位图 (need ≤ 12 < 64; 即时套只有 1 位, 精测套全 1)
        int wantedView;           // 玩家当前需要但还没烘的视角 (异步精测优先补这个)
        BakedSet(ResourceLocation skin, long cacheKey, int[] tex, int flatKind, boolean vertical, int res,
                 float qw, float qh, float ox, float oy, float oz) {
            this.skin = skin; this.cacheKey = cacheKey; this.tex = tex; this.flatKind = flatKind; this.vertical = vertical; this.res = res;
            this.quadW = qw; this.quadH = qh; this.offX = ox; this.offY = oy; this.offZ = oz;
            this.vramBytes = (long) tex.length * res * res * 4L;
        }

        boolean hasView(int i) { return (bakedMask & (1L << i)) != 0; }

        /** 最近的已烘焙视角 (环形扫描; 即时套在精测补齐期间玩家转身时先用旧角度顶着)。 */
        int nearestBaked(int i) {
            if (hasView(i)) return i;
            for (int d = 1; d < tex.length; d++) {
                int a = ((i - d) % tex.length + tex.length) % tex.length;
                if (hasView(a)) return a;
                int b = (i + d) % tex.length;
                if (hasView(b)) return b;
            }
            return 0;
        }
    }

    /** 异步整套烘焙 (新生物首烘精测 / 90s 周期重测): 每步执行 1 次烘焙, 由帧末队列按时间预算
     *  分帧推进 —— 替代旧版在 Pre 事件里同步跑 38 次烘焙 (新生物卡 0.x s / P 键重载卡 2-3s)。
     *  测量逻辑与 measureSilhouette 逐行同构 (展平成状态机: 尝试 × 方向 × 相位 × 头部姿态),
     *  测完按最终窗口烘全部视角并原子替换旧套。 */
    private static final class PendingBake {
        final RState st;
        final Object entity, renderer;
        final ResourceLocation skin;
        final long key;
        final int need;
        final boolean vertical, animate, dyn;
        final float ew, eh;
        final ByteBuffer buf = ByteBuffer.allocateDirect(BB_RES * BB_RES * 4).order(ByteOrder.nativeOrder());
        float partial;
        float w;                  // 当前测量窗口边长 (剪影贴边时加倍重测)
        int attempt, v, p, h;     // 测量游标
        final int[] mm = {BB_RES, -1, BB_RES, -1};
        float cx, cy, maxExt;
        boolean edge, precheckDone;
        int stage;                // 0=补齐即时套缺视角, 1=测量, 2=烘新套视角
        int[] tex;                // stage 1: 新套纹理 (全部烘完才原子替换, 旧套继续画)
        long bakedMask;
        int viewsDone, res;
        float half;               // 接受窗口后捕获 (视角烘焙用, 不再读 st.bb* —— 同渲染器多 pending 并发不串窗口)
        final Object bakeModel;   // 换模型渲染器 (Lycanites): Pre 时捕获的该实体模型 (帧末 mainModel 可能已被换走)
        PendingBake(RState st, Object entity, Object renderer, ResourceLocation skin, long key, int need,
                    float partial, boolean vertical, boolean animate, boolean dyn, float ew, float eh, Object bakeModel) {
            this.st = st; this.entity = entity; this.renderer = renderer; this.skin = skin; this.key = key; this.need = need;
            this.partial = partial; this.vertical = vertical; this.animate = animate; this.dyn = dyn;
            this.ew = ew; this.eh = eh;
            this.w = Math.max(ew, eh) * 4f + 8f;
            this.bakeModel = bakeModel;
        }
    }

    private static final class Baked {
        Object part, anchor;
        List<Object> boxes;
        float[] R;          // 3x3 row-major
        float[] t;          // 平移
        List<Object> chain; // anchor 子 -> part (含), 用于自愈联动还原
        float[] recorded;   // bake 时 [rotX,rotY,rotZ,offX,offY,offZ]
        boolean origShow;
    }

    private static final class Eliminated {
        Object pivot, realParent, curParentAtElim;
        List<Object> children;
        Map<Object, float[]> childRotBackup = new IdentityHashMap<>();
        float[] recordedAng;
        boolean pivotWasInvisible;
    }

    private static final class LodPart {
        final Object part;
        final Field showF;
        final int maxDim;
        final boolean origShow;
        LodPart(Object part, Field showF, int maxDim, boolean origShow) {
            this.part = part; this.showF = showF; this.maxDim = maxDim; this.origShow = origShow;
        }
    }

    private final Map<Object, RState> states = new IdentityHashMap<>();
    private final Set<Object> patchedRenderers = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
    private int partsHiddenGlobal = 0, modelsPatchedGlobal = 0;
    private boolean announced = false;

    private Field posXF, posYF, posZF;

    // ================= 初始化 =================

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent e) {
        if (e.getSide() != Side.CLIENT) return;
        // getSuggestedConfigurationFile 生产已验证可用 (SRG); 目录下显式指定 Featherweight.cfg
        File cfgFile = new File(e.getSuggestedConfigurationFile().getParentFile(), "Featherweight.cfg");
        try {
            File logDir = new File(cfgFile.getParentFile().getParentFile(), "logs");
            logDir.mkdirs();
            logw = new PrintWriter(new FileWriter(new File(logDir, "Featherweight.log"), true));
            bakeDumpDir = logDir;
        log("INFO", "--- Featherweight 1.0 启动 ---");
        } catch (Throwable ignored) {}
        loadConfig(cfgFile);
        resolveFields();
        keyMode = new KeyBinding("Cycle Model Lite mode", 24, "Model Lite");   // O
        keyLod  = new KeyBinding("Toggle Model Lite (all features)",  25, "Model Lite");  // P 总开关
        ClientRegistry.registerKeyBinding(keyMode);
        ClientRegistry.registerKeyBinding(keyLod);
        MinecraftForge.EVENT_BUS.register(this);
        log("INFO", "registered: enabled=" + modEnabled + ", mode=" + mode + ", merge=" + mergeMode + " (observe " + observeFrames
                + "f), lod=" + lodEnabled + "@" + (int) lodDistance + "m/keep>=" + lodKeepMinDim);
    }

    private void loadConfig(File cfgFile) {
        try {
            cfg = new Configuration(cfgFile);
            cfg.load();
            mode = cfg.getInt("mode", "general", 1, 0, 6,
                    "0=disabled | 1=joints only | 2: small parts+tips | 3: tips shortened | 4: limbs gone | 5: torso only | 6: all hidden");
            modEnabled = cfg.getBoolean("enabled", "general", true, "Master switch for ALL ModelLite features (P key toggles)");
            clampShadow = cfg.getBoolean("clampShadowSize", "general", true, "Clamp parasite shadow size");
            maxShadow = cfg.get("general", "maxShadowSize", 1.2, "Max shadow size").getDouble();
            enabledPrefixes = cfg.get("general", "enabledPrefixes",
                    new String[]{"com.dhanantry.scapeandrunparasites"},
                    "Only patch models whose class name starts with one of these prefixes").getStringList();
            neverHide = cfg.get("general", "neverHideParts",
                    new String[]{"teeth", "tooth", "eye", "spike", "spine", "horn", "claw", "talon", "headwear"},
                    "Part names containing these are never hidden").getStringList();
            alwaysHide = cfg.get("general", "alwaysHideParts",
                    new String[]{"jointdont", "joint", "jd"},
                    "Part names containing these are always hidden").getStringList();
            lodEnabled = cfg.getBoolean("lodEnabled", "lod", true, "Distance-based LOD (size-cull mode only)");
            lodDistance = cfg.get("lod", "lodDistance", 32.0, "Distance (blocks) where LOD kicks in").getDouble();
            lodHysteresis = cfg.get("lod", "lodHysteresis", 8.0, "Hysteresis (blocks)").getDouble();
            lodKeepMinDim = cfg.get("lod", "lodKeepMinDim", 8, "Keep parts whose max box dimension >= this (px)").getInt();
            mergeMode = cfg.getBoolean("mergeMode", "merge", false, "Static-subtree merging (Shift+O toggles)");
            observeFrames = cfg.get("merge", "observeFrames", 60, "Frames to watch parts before merging").getInt();
            if (observeFrames < 10) observeFrames = 10;
            billboardDistance = cfg.get("billboard", "billboardDistance", 4.0, "0=always | 4..128=beyond this distance | -1=off").getDouble();
        billboardQuality = cfg.get("billboard", "billboardQuality", 10, "0=invisible | 1=flat color | 2=flat silhouette | 3/4/5/6=static 1/2/4/8 views | 7=4 views/2s cycle | 8=8 views/5tick | 9=8 views/1tick | 10=8 views/1tick HD (2x bake res)").getInt();
        if (billboardQuality < 0) billboardQuality = 0;
        if (billboardQuality > 10) billboardQuality = 10;
        billboardVramMb = cfg.get("billboard", "billboardVramMb", 256,
                "VRAM budget (MB) for baked billboard sprites; sets not drawn for 60s are LRU-evicted beyond this").getInt();
        if (billboardVramMb < 64) billboardVramMb = 64;
            debugLog = cfg.getBoolean("general", "debugLog", false,
                    "Verbose DEBUG logging (per-set sprite bake lines); off = clean log");
            allEntities = cfg.getBoolean("allEntities", "general", true,
                    "Apply cull/LOD/merge/billboard to ALL entities incl. vanilla (false = only enabledPrefixes)");
            if (cfg.hasChanged()) cfg.save();
        } catch (Throwable t) {
            log("ERROR", "config load failed, using defaults (" + t + ")");
        }
    }

    // ================= 事件入口 =================

    /** 每渲染帧 +1 (观察/自愈按帧去重的时钟)。 */
    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent e) {
        if (e.phase == TickEvent.Phase.START) { clientFrame++; frameActiveSets = 0; frameBakeNs = 0; maybeEvictVram(); return; }
        if (!modEnabled) { bbQueue.clear(); clearPendingBakes(); return; }   // 总开关关闭: 不处理重烘队列
        // 帧末: 异步整套精测 (新生物/90s 重测) + 本帧排队的动态档重烘, 全局一次 FBO 会话统一处理
        // (摊平 FBO 切换开销), 共享每帧时间预算 —— 烘不完的顺延下一帧, 任何一帧都不被烘焙拖长
        if (bbQueue.isEmpty() && pendingBakes.isEmpty()) return;
        long budget = BAKE_BUDGET_NS - frameBakeNs;
        if (budget < 1_000_000L) return;   // 即时首烘已用满预算: 本帧不开工
        if (!beginFboSession()) { bbQueue.clear(); clearPendingBakes(); return; }
        long deadline = System.nanoTime() + budget;
        try {
            // 异步整套精测: 即时套补视角 (stage 0) 优先 —— 玩家 1-2s 内就能转身看各角度;
            // 其余 (测量/重烘) 按跨帧游标轮转, 公平分预算。旧版每帧从 0 重扫 = 预算只够走
            // 前 3 步, 排后面的 pending 饥饿十几秒 (表现为「一直只有 1-2 个角度」)。
            int cursor = pendingCursor;
            while (!pendingBakes.isEmpty() && System.nanoTime() < deadline) {
                if (cursor >= pendingBakes.size()) cursor = 0;
                int pick = -1;
                for (int k = 0; k < pendingBakes.size(); k++) {
                    int i = (cursor + k) % pendingBakes.size();
                    if (pendingBakes.get(i).stage == 0) { pick = i; break; }
                }
                if (pick < 0) pick = cursor;
                PendingBake pb = pendingBakes.get(pick);
                boolean done;
                bakeModelOverride = pb.bakeModel;   // 换模型渲染器 (Lycanites): 用 Pre 时捕获的该实体模型, 帧末 mainModel 可能已被别的实体换走
                try { done = stepPending(pb); }
                catch (Throwable t) {
                    log("ERROR", "billboard pending bake failed on " + pb.renderer.getClass().getSimpleName() + ": " + t);
                    deleteBbTex(pb.tex);
                    done = true;
                }
                if (done) {
                    pendingBakes.remove(pick);
                    cursor = pendingBakes.isEmpty() ? 0 : pick % pendingBakes.size();
                } else {
                    cursor = (pick + 1) % pendingBakes.size();
                }
            }
            pendingCursor = cursor;
            // 动态档刷新 (视角轮转)
            while (!bbQueue.isEmpty() && System.nanoTime() < deadline) {
                Object[] job = bbQueue.get(0);
                RState st = (RState) job[0];
                Object renderer = job[1], entity = job[2];
                ResourceLocation skin = (ResourceLocation) job[3];
                BakedSet set = (BakedSet) job[4];
                int view = (Integer) job[5];
                float partial = (Float) job[6];
                bakeModelOverride = job.length > 7 ? (Object) job[7] : null;
                if (st.bbSets.get(set.cacheKey) == set) {   // 套已被替换/淘汰 (重测/变体上限): 旧纹理已释放, 跳过
                    bakeOnce(st, entity, renderer, st.bbSize * 0.5f, st.bbCX, st.bbCY, st.bbCZ,
                            viewDeg(set, view), viewElev(set, view), true, partial, set.tex[view], skin, null, set.res, null, null);
                }
                bbQueue.remove(0);
            }
            bakeModelOverride = null;
        } catch (Throwable t) {
            log("ERROR", "billboard refresh failed: " + t);
            bbQueue.clear();
            bakeModelOverride = null;   // 异常路径也不能把模型覆盖漏给下一帧的伴随/同步烘焙
        } finally {
            endFboSession();
        }
    }

    @SubscribeEvent
    public void onRenderLiving(RenderLivingEvent.Pre e) {
        if (!modEnabled) return;   // 总开关关闭: 完全放行原版渲染 (还原在 setEnabled/reloadAll 里做)
        Object renderer = e.getRenderer();
        if (renderer == null) return;
        RState st = states.get(renderer);
        if (st == null) { st = new RState(); states.put(renderer, st); }
        if (!st.patched) {
            st.patched = true;
            patchRenderer(renderer, st);
        }
        // 换模型渲染器 (Lycanites RenderCreature.doRender 每帧按实体亚种换 mainModel):
        // 检出新模型实例 => 补同样的剔除补丁 (否则该模型原版不剔除 + 烘焙窗口/形状按旧模型算)
        try {
            if (st.mainModelField != null) {
                Object fresh = st.mainModelField.get(renderer);
                if (fresh instanceof ModelBase && fresh != st.patchedMain) {
                    st.modelSwaps = true;
                    if (st.patchedModels.add(fresh)) {
                        collectParts(fresh, st);
                        if (!mergeMode && mode > 0) patchModel(fresh, st);
                    }
                }
            }
        } catch (Throwable ignored) {}
        // RenderCosmical 主体会发两次 Pre: super.doRender 一次 + doRenderCosmical 一次。
        // 第二次是受击虚影叠加层 (alpha=shadowDamageR 的 3D 模型叠加): billboard 已画时取消它,
        // 改由 drawBillboard 画 2D 版 (1.2x 半透明 quad); 近处原版渲染时照常放行 (原版叠加层)。
        Object preEntity = e.getEntity();
        if (preEntity != null && preEntity == lastPreEntity && clientFrame == lastPreFrame) {
            if (lastPreDrawn) e.setCanceled(true);
            return;
        }
        lastPreEntity = preEntity;
        lastPreFrame = clientFrame;
        lastPreDrawn = false;
        // billboard: 超距实体取消原渲染, 画面向相机的 impostor quad (与剔除/合并共存)
        // 质量 0 = 纯隐形, 只需取消渲染 —— 不依赖 GL 就绪, 也不被 bbFailed 挡住
        // 通用自动兼容: 非 SRP 前缀的实体走同一套 billboard 管线 (allEntities=false 时排除
        // 原版实体与有层渲染器); 资格按渲染器缓存一次, 之后每帧零开销。
        if (billboardDistance >= 0 && allEntities && !st.billboardable && !st.genChecked) {
            st.genChecked = true;
            st.genOk = genericBillboardOk(renderer, e.getEntity());
            if (st.genOk) log("INFO", "generic billboard enabled: " + e.getEntity().getClass().getSimpleName()
                    + " (" + renderer.getClass().getSimpleName() + ")");
        }
        boolean bbable = st.billboardable || st.genOk;
        boolean bbDrawOk = !st.bbFailed && glsReady && M_MODELRENDER != null && M_BINDTEXTURE != null;
        if (st.bbFailed && clientFrame >= st.bbRetryFrame) st.bbFailed = false;   // 冷却后重试: 一次异常不再永久禁用
        // mode 6 = 全部隐藏: 烘焙必然空剪影 -> 40 帧重试循环空耗 FBO, 直接走原版 (同样不可见)
        if (billboardDistance >= 0 && bbable && mode < 6 && (billboardQuality <= 0 || bbDrawOk)) {
            try {
                boolean drawn = handleBillboard(e, renderer, st);
                lastPreDrawn = drawn;
                handleCompanions(e.getEntity(), st, drawn, e.getPartialRenderTick());   // 伴随部件实体随父实体一起隐藏/恢复
                if (drawn) return;
            } catch (Throwable t) {
                java.io.StringWriter sw = new java.io.StringWriter();
                t.printStackTrace(new java.io.PrintWriter(sw));
                log("ERROR", "billboard failed on " + renderer.getClass().getSimpleName() + ": " + t + "\n" + sw);
                st.bbFailed = true;
                st.bbFailStreak++;
                st.bbRetryFrame = clientFrame + Math.min(600 << Math.min(st.bbFailStreak - 1, 4), 12000);   // 指数退避, 10min 封顶
            }
        }
        try { handleCompanions(e.getEntity(), st, false, e.getPartialRenderTick()); } catch (Throwable ignored) {}
        if (mergeMode && mode > 0 && !st.mergeFailed && fieldsReady) {
            try {
                mergeTick(renderer, st);
            } catch (Throwable t) {
                log("ERROR", "merge failed on " + renderer.getClass().getSimpleName() + ": " + t);
                try { restoreMerge(st); } catch (Throwable ignored) {}
                st.mergeFailed = true;
            }
        } else if (!mergeMode && lodEnabled && mode > 0) {
            try {
                applyLod(renderer, e.getEntity(), st);
            } catch (Throwable t) {
                log("ERROR", "lod failed on " + renderer.getClass().getSimpleName() + ": " + t);
                st.mergeFailed = true;
            }
        }
    }

    // ================= 首次补丁 (尺寸剔除 + 阴影 + 部件收集) =================

    private void patchRenderer(Object renderer, RState st) {
        int before = partsHiddenGlobal;
        try {
            Field mainModelF = field(renderer.getClass(), "field_77045_g", "mainModel");
            Object mainModel = mainModelF == null ? null : mainModelF.get(renderer);
            boolean mainOwned = mainModel != null && (allEntities || prefixEnabled(mainModel.getClass().getName()));
            st.billboardable = mainOwned;
            st.mainModelField = mainModelF;
            st.patchedMain = mainModel;
            st.patchedModels = new java.util.HashSet<>();
            if (mainModel != null) st.patchedModels.add(mainModel);
            if (mainOwned) {
                modelsPatchedGlobal++;
                st.allModels.add(new Object[]{mainModel, renderer});
                collectParts(mainModel, st);
                if (!mergeMode && mode > 0) patchModel(mainModel, st);
            }
            for (Class<?> k = renderer.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                for (Field f : k.getDeclaredFields()) {
                    if (f.getType().isPrimitive() || f.getType() == String.class) continue;
                    try { f.setAccessible(true); } catch (Exception ignored) { continue; }
                    Object v;
                    try { v = f.get(renderer); } catch (Exception ignored) { continue; }
                    if (v == null || v == mainModel) continue;
                    if (!(v instanceof ModelBase)) continue;   // 只收真模型: allEntities 模式下渲染器上还有 RenderManager/layerRenderers 等非模型字段, 收进去会在烘焙时 CCE
                    if (!allEntities && !prefixEnabled(v.getClass().getName())) continue;
                    modelsPatchedGlobal++;
                    st.allModels.add(new Object[]{v, renderer});
                    collectParts(v, st);
                    if (!mergeMode && mode > 0) patchModel(v, st);
                }
            }
            buildSkinSwitch(renderer, st);
            if (clampShadow && mainOwned) {
                try {
                    Field shadowF = field(renderer.getClass(), "field_76989_e", "shadowSize");
                    if (shadowF != null) {
                        Object v = shadowF.get(renderer);
                        if (v instanceof Float && (Float) v > maxShadow) {
                            shadowF.setFloat(renderer, (float) maxShadow);
                        }
                    }
                } catch (Throwable t) {
                    log("WARN", "shadow clamp failed on " + renderer.getClass().getSimpleName() + ": " + t);
                }
            }
        } catch (Throwable t) {
            log("ERROR", "patch failed on " + renderer.getClass().getName() + ": " + t);
        }
        int hid = partsHiddenGlobal - before;
        if (hid > 0) log("DEBUG", "patched " + renderer.getClass().getSimpleName() + ": 隐藏 " + hid + " 部件 (mode " + mode + ")");
        if (!announced && partsHiddenGlobal > 0 && !mergeMode) {
            announced = true;
            chatL("modellite.chat.applied", "Applied: mode %s (%s), %s parts hidden / %s models",
                    mode, modeName(mode), partsHiddenGlobal, modelsPatchedGlobal);
        }
    }

    private void collectParts(Object model, RState st) {
        for (Class<?> k = model.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (f.getType() != ModelRenderer.class) continue;
                try { f.setAccessible(true); } catch (Exception ignored) { continue; }
                Object part;
                try { part = f.get(model); } catch (Exception ignored) { continue; }
                if (part == null) continue;
                st.allParts.add(part);
                st.partNames.put(part, f.getName());
            }
        }
    }

    /** 多静态模型渲染器 (RenderTendril 8 种触手 / RenderBiomass 2 种生物质): 原版 renderModel
     *  按 getSkin() 切换静态模型, 而字段扫描会把全部模型收进 allModels —— 全烘会把 8 种触手
     *  叠成一坨 (长臂兽打下来的触手形状奇怪, quad 10.6m)。烘焙时按皮肤只取对应的那个模型。 */
    private void buildSkinSwitch(Object renderer, RState st) {
        String cn = renderer.getClass().getSimpleName();
        String[][] table;
        if ("RenderTendril".equals(cn)) {
            table = new String[][]{{"1", "shyco"}, {"2", "nogla"}, {"3", "canra"}, {"4", "bano"},
                    {"5", "esor"}, {"6", "anged"}, {"7", "dragoneLW"}, {"8", "dragoneRW"}};
        } else if ("RenderBiomass".equals(cn)) {
            table = new String[][]{{"1", "modelV"}, {"2", "modelV"}, {"3", "modelV"},
                    {"4", "modelP"}, {"5", "modelP"}, {"6", "modelP"}};
        } else return;
        try {
            int[] skins = new int[table.length];
            Field[] fields = new Field[table.length];
            for (int i = 0; i < table.length; i++) {
                skins[i] = Integer.parseInt(table[i][0]);
                fields[i] = renderer.getClass().getDeclaredField(table[i][1]);
                fields[i].setAccessible(true);
            }
            st.skinSwitchSkin = skins;
            st.skinSwitchField = fields;
        } catch (Throwable t) {
            log("WARN", "skin switch resolve failed on " + cn + ": " + t);
        }
    }

    /** 该实体应烘的模型 (多静态模型渲染器按 getSkin() 切换; null = 无切换, 烘全部)。 */
    private Object skinSwitchModel(RState st, Object entity) {
        if (st.skinSwitchField == null || entity == null) return null;
        try {
            if (st.skinMethod == null) st.skinMethod = findMethod(entity.getClass(), new String[]{"getSkin"}, 0);
            if (st.skinMethod == null) return null;
            int skin = ((Number) st.skinMethod.invoke(entity)).intValue();
            for (int i = 0; i < st.skinSwitchSkin.length; i++)
                if (st.skinSwitchSkin[i] == skin) return st.skinSwitchField[i].get(null);
        } catch (Throwable ignored) {}
        return null;
    }

    /** 换模型渲染器的当前 mainModel (Pre 时 = 本实体的亚种模型)。仅在 modelSwaps 渲染器上使用。 */
    private Object freshBakeModel(RState st, Object renderer) {
        if (st.mainModelField == null) return null;
        try {
            Object m = st.mainModelField.get(renderer);
            return m instanceof ModelBase ? m : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 尺寸/树形剔除 (O 键 mode 0-6), 子树安全。
     *  mode 1: 仅关节 | 2: +<=3px+叶子 | 3: +末梢2层 | 4: +<=7px+末梢4层
     *  5: 仅躯干(保留 >=0.7*模型最大盒, 其余整枝砍) | 6: 全部隐藏。
     *  末梢砍按 height(距叶子层数)<=K: height 向根单调增, 砍低处不会孤立高处部件,
     *  因此从末端缩短肢体不会产生悬空断肢。neverHide 部件自身不被选为目标,
     *  但会随所在枝被砍 (眼/牙在头上位置高通常幸存, 爪/刺在枝端随枝消失)。 */
    private void patchModel(Object model, RState st) {
        if (mode == 0) return;
        // 1) 收集部件 (字段去重)
        List<Object> parts = new ArrayList<>();
        Map<Object, String> names = new IdentityHashMap<>();
        for (Class<?> k = model.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (f.getType() != ModelRenderer.class) continue;
                try { f.setAccessible(true); } catch (Exception ignored) { continue; }
                Object part;
                try { part = f.get(model); } catch (Exception ignored) { continue; }
                if (part == null || names.containsKey(part)) continue;
                parts.add(part);
                names.put(part, f.getName());
            }
        }
        if (parts.isEmpty()) return;
        // 2) height (距叶子层数)
        Map<Object, Integer> height = new IdentityHashMap<>();
        for (Object p : parts) heightOf(p, height);
        // 3) mode 5 躯干阈值: 只保留 >= max(0.7*模型最大盒, 8px) 且 height>4 的部件
        //    (>=8px 严格大于 mode4 的 <=7px 阈值, height>4 严格大于 mode4 的 K=4,
        //     保证 mode5 的隐藏集包含 mode4 —— 档位单调, 不会出现 5 比 4 剔得少)
        int modelMax = 0;
        if (mode == 5) {
            for (Object p : parts) { Integer mx = maxDim(p); if (mx != null && mx > modelMax) modelMax = mx; }
        }
        int keepThr = Math.max(Math.round(modelMax * 0.7f), 8);
        Map<Object, Boolean> keepMemo = new IdentityHashMap<>();
        // 4) 应用规则
        int K = (mode == 2) ? 0 : (mode == 3) ? 2 : 4;
        int px = (mode == 4) ? 7 : 3;
        for (Object p : parts) {
            if (st.showBackup.containsKey(p) || st.cubeBackup.containsKey(p)) continue;
            String name = names.get(p).toLowerCase();
            if (mode < 6 && matches(name, neverHide)) continue;
            boolean hide = false, branchCut = false;
            if (mode <= 4) {
                hide = mode >= 1 && matches(name, alwaysHide);
                if (!hide && mode >= 2) {
                    Integer mx = maxDim(p);
                    if (mx != null && mx <= px) hide = true;
                    if (!hide && height.get(p) <= K) { hide = true; branchCut = true; }
                }
            } else if (mode == 5) {
                Integer mx = maxDim(p);
                boolean keep = mx != null && mx >= keepThr && height.get(p) > 4;
                if (!keep) {
                    hide = true;
                    // 子树里有保留部件 -> 只清自身盒子(走廊); 没有 -> 整枝砍
                    branchCut = !subtreeHasKeep(p, keepThr, height, keepMemo);
                }
            } else {   // mode 6: 全部隐藏
                hide = true;
                branchCut = true;
            }
            if (!hide) continue;
            if (branchCut) {
                try {
                    if (F_SHOWMODEL == null) continue;
                    st.showBackup.put(p, (Boolean) F_SHOWMODEL.get(p));
                    F_SHOWMODEL.set(p, false);
                } catch (Exception ignored) { continue; }
            } else {
                hideSubtreeSafe(p, st.cubeBackup, st.showBackup);
            }
            partsHiddenGlobal++;
        }
    }

    /** height = 到最深叶子的层数 (叶子=0), 带环保护的记忆化 DFS。 */
    private int heightOf(Object p, Map<Object, Integer> memo) {
        Integer m = memo.get(p);
        if (m != null) return m;
        memo.put(p, -1);   // 环保护
        int h = 0;
        List<?> kids = getChildren(p);
        if (kids != null) {
            for (Object c : kids) {
                int ch = memo.containsKey(c) ? memo.get(c) : heightOf(c, memo);
                if (ch < 0) ch = 0;
                if (ch + 1 > h) h = ch + 1;
            }
        }
        memo.put(p, h);
        return h;
    }

    /** p 的子树里是否有保留部件 (mode 5 走廊判定): >=keepThr 且 height>4。 */
    private boolean subtreeHasKeep(Object p, int keepThr, Map<Object, Integer> height, Map<Object, Boolean> memo) {
        Boolean m = memo.get(p);
        if (m != null) return m;
        memo.put(p, false);   // 环保护
        Integer mx = maxDim(p);
        Integer h = height.get(p);
        boolean r = mx != null && mx >= keepThr && h != null && h > 4;
        if (!r) {
            List<?> kids = getChildren(p);
            if (kids != null) {
                for (Object c : kids) {
                    if (subtreeHasKeep(c, keepThr, height, memo)) { r = true; break; }
                }
            }
        }
        memo.put(p, r);
        return r;
    }

    /** 子树安全隐藏: 有子部件 -> 清空盒子保留枢轴; 叶子 -> showModel=false。 */
    private void hideSubtreeSafe(Object part, Map<Object, List<Object>> cubeBk, Map<Object, Boolean> showBk) {
        try {
            List<?> kids = getChildren(part);
            if (kids != null && !kids.isEmpty()) {
                List<?> cubes = getCubes(part);
                if (cubes != null && !cubes.isEmpty()) {
                    cubeBk.put(part, new ArrayList<Object>(cubes));
                    cubes.clear();
                    if (F_COMPILED != null) F_COMPILED.set(part, false);
                }
            } else {
                if (F_SHOWMODEL != null) {
                    showBk.put(part, (Boolean) F_SHOWMODEL.get(part));
                    F_SHOWMODEL.set(part, false);
                }
            }
        } catch (Exception ignored) {}
    }

    // ================= 模型合并 (Shift+O) =================

    private void mergeTick(Object renderer, RState st) throws IllegalAccessException {
        if (st.allParts.size() < MIN_MERGE_PARTS) {
            // 模型太小: 合并省不掉多少开销, 直接改用尺寸剔除
            st.mergeFailed = true;
            for (Object[] mr : st.allModels) {
                try { patchModel(mr[0], st); } catch (Throwable ignored) {}
            }
            log("INFO", "merge skipped on " + renderer.getClass().getSimpleName() + ": parts "
                    + st.allParts.size() + " < " + MIN_MERGE_PARTS + ", applied size cull instead");
            return;
        }
        if (!st.merged) {
            if (st.lastObsFrame == clientFrame) return;   // 同帧多个实体共享渲染器, 只观察一次
            st.lastObsFrame = clientFrame;
            observeStep(st);
            if (st.frames >= observeFrames + 2) {
                doMerge(renderer, st);
            }
        } else {
            if (st.lastHealFrame == clientFrame) return;  // 模型共享, 自愈每渲染器每帧一次即可
            st.lastHealFrame = clientFrame;
            selfHeal(st);
        }
    }

    /** 观察一步 (每渲染器每帧一次): 记录基线 / 检测变化。无临时分配。 */
    private void observeStep(RState st) {
        st.frames++;
        if (st.frames == 2) {
            // 第 2 帧起记录 (第 1 帧是构造器初值, 会被动画覆盖)
            for (Object p : st.allParts) {
                if (!st.observe.containsKey(p)) {
                    float[] a = readAng(p);
                    if (a != null) st.observe.put(p, a);
                }
            }
        } else if (st.frames > 2) {
            for (Object p : st.allParts) {
                float[] base = st.observe.get(p);
                if (base == null) continue;
                if (angChanged(p, base)) {
                    st.changed.add(p);
                    readAngInto(p, base);   // 基线原地更新为当前值
                }
            }
        }
    }

    private void doMerge(Object renderer, RState st) throws IllegalAccessException {
        List<Object> parts = st.allParts;
        Set<Object> partSet = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        partSet.addAll(parts);
        // 父地图 (当前 childModels)
        Map<Object, Object> parent = new IdentityHashMap<>();
        for (Object p : parts) {
            List<?> kids = getChildren(p);
            if (kids == null) continue;
            for (Object c : kids) if (partSet.contains(c)) parent.put(c, p);
        }
        st.curParent.putAll(parent);
        Set<Object> roots = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        for (Object p : parts) if (!st.curParent.containsKey(p)) roots.add(p);

        // 按深度处理 (浅 -> 深), 保证父先于子被折叠
        Map<Object, Integer> depth = new IdentityHashMap<>();
        for (Object p : parts) {
            int d = 0; Object cur = p;
            while (cur != null && st.curParent.containsKey(cur) && d < 100) {
                cur = st.curParent.get(cur); d++;
            }
            depth.put(p, d);
        }
        List<Object> order = new ArrayList<>(parts);
        order.sort((a, b) -> Integer.compare(depth.get(a), depth.get(b)));

        Set<Object> eliminated = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        for (Object j : order) {
            if (roots.contains(j) || st.changed.contains(j) || eliminated.contains(j)) continue;
            float[] ang = readAng(j);
            if (ang == null || Math.abs(ang[0]) + Math.abs(ang[1]) + Math.abs(ang[2]) > 1e-6f) continue; // 旋转枢轴保留
            float[] off = readOff(j);
            if (off != null && Math.abs(off[0]) + Math.abs(off[1]) + Math.abs(off[2]) > 1e-6f) continue; // offset 守卫
            List<Object> kids = getChildren(j);
            if (kids == null || kids.isEmpty()) continue;
            // 折叠: 子部件 rotPoint += J 的 (已折叠) rotPoint, 重新挂到 J 的当前父
            float[] rotJ = readRot(j);
            Object curP = st.curParent.get(j);
            Eliminated el = new Eliminated();
            el.pivot = j;
            el.realParent = parent.get(j);
            el.curParentAtElim = curP;
            el.children = new ArrayList<>(kids);
            el.recordedAng = ang.clone();
            el.pivotWasInvisible = isInvisibleJoint(st.partNames.get(j), j);
            for (Object c : el.children) {
                float[] rotC = readRot(c);
                if (!st.rotBackup.containsKey(c)) st.rotBackup.put(c, rotC.clone());
                el.childRotBackup.put(c, rotC.clone());
                writeRot(c, rotC[0] + rotJ[0], rotC[1] + rotJ[1], rotC[2] + rotJ[2]);
                kids.remove(c);   // 从 J 的 childModels 摘下 (el.children 是副本, 安全)
                if (curP != null) addChild(curP, c);
                st.curParent.put(c, curP);
            }
            if (curP != null) removeFromChildren(curP, j);
            st.eliminated.add(el);
            eliminated.add(j);
        }

        // bake: 静态部件盒子并入锚点 (动画部件或静态根)
        Set<Object> anchors = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        anchors.addAll(st.changed);
        anchors.addAll(roots);
        // 分类: 隐形关节 vs 可 bake 部件
        Set<Object> invisibleJoints = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
        for (Object s : parts) {
            if (roots.contains(s) || st.changed.contains(s) || eliminated.contains(s)) continue;
            if (isInvisibleJoint(st.partNames.get(s), s)) invisibleJoints.add(s);
        }
        // 渲染判定: 动画部件/根/带子的隐形关节枢轴 仍需渲染;
        // 静态部件只有在其子树完全没有任何渲染部件时才能整体隐藏, 否则保留为空枢轴
        Map<Object, Boolean> renderedSelf = new IdentityHashMap<>();
        for (Object p : parts) {
            boolean r = st.changed.contains(p) || roots.contains(p);
            if (!r && invisibleJoints.contains(p)) {
                List<?> kids = getChildren(p);
                r = kids != null && !kids.isEmpty();
            }
            renderedSelf.put(p, r);
        }
        Map<Object, Boolean> hasRenderedDesc = new IdentityHashMap<>();
        for (Object p : parts) hasRenderedDesc(p, parts, renderedSelf, hasRenderedDesc);
        int bakedCount = 0, droppedCount = 0, hiddenCount = 0;
        for (Object s : parts) {
            if (roots.contains(s) || st.changed.contains(s) || eliminated.contains(s)) continue;
            if (invisibleJoints.contains(s)) {
                // 隐形关节: 直接丢弃 (盒子不并入), 子树安全
                hideSubtreeSafe(s, st.cubeBackup, st.showBackup);
                st.dropped.add(new Object[]{s, st.showBackup.containsKey(s) ? st.showBackup.get(s) : Boolean.TRUE});
                droppedCount++;
                continue;
            }
            float[] m = composeToAnchor(s, st, anchors);
            if (m == null) continue;   // 链上有 offset/异常, 保留原样
            List<Object> boxes = getCubes(s);
            if (boxes == null || boxes.isEmpty()) continue;
            transformBoxes(boxes, m);
            Object anchor = st.curParent.get(s);
            while (anchor != null && !anchors.contains(anchor)) anchor = st.curParent.get(anchor);
            if (anchor == null) continue;
            List<Object> anchorCubes = getCubes(anchor);
            if (anchorCubes == null) continue;
            List<Object> moved = new ArrayList<>(boxes);
            anchorCubes.addAll(moved);
            boxes.clear();
            if (F_COMPILED != null) { F_COMPILED.set(anchor, false); F_COMPILED.set(s, false); }
            boolean canHide = !hasRenderedDesc(s, parts, renderedSelf, hasRenderedDesc);
            Baked bp = new Baked();
            bp.part = s; bp.anchor = anchor; bp.boxes = moved;
            bp.R = new float[]{m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7], m[8]};
            bp.t = new float[]{m[9], m[10], m[11]};
            bp.chain = chainOf(s, st, anchors);
            bp.recorded = readAng(s);
            bp.origShow = true;
            if (F_SHOWMODEL != null) { bp.origShow = (Boolean) F_SHOWMODEL.get(s); if (canHide) F_SHOWMODEL.set(s, false); }
            st.baked.add(bp);
            bakedCount++;
            if (canHide) hiddenCount++;
        }
        // 被消除枢轴的盒子: 隐形关节丢弃, 其余并入锚点
        for (Eliminated el : st.eliminated) {
            if (el.pivotWasInvisible) {
                List<Object> cubes = getCubes(el.pivot);
                if (cubes != null && !cubes.isEmpty()) { st.cubeBackup.put(el.pivot, new ArrayList<Object>(cubes)); cubes.clear(); }
                continue;
            }
            float[] m = composeFrom(el.pivot, el.curParentAtElim, st, anchors);
            if (m == null) continue;
            List<Object> boxes = getCubes(el.pivot);
            if (boxes == null || boxes.isEmpty()) continue;
            transformBoxes(boxes, m);
            Object anchor = el.curParentAtElim;
            while (anchor != null && !anchors.contains(anchor)) anchor = st.curParent.get(anchor);
            if (anchor == null) continue;
            List<Object> anchorCubes = getCubes(anchor);
            if (anchorCubes == null) continue;
            List<Object> moved = new ArrayList<>(boxes);
            anchorCubes.addAll(moved);
            boxes.clear();
            if (F_COMPILED != null) { F_COMPILED.set(anchor, false); F_COMPILED.set(el.pivot, false); }
            Baked bp = new Baked();
            bp.part = el.pivot; bp.anchor = anchor; bp.boxes = moved;
            bp.R = new float[]{m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7], m[8]};
            bp.t = new float[]{m[9], m[10], m[11]};
            bp.chain = chainOf(el.pivot, st, anchors);
            bp.recorded = readAng(el.pivot);
            bp.origShow = true;
            if (F_SHOWMODEL != null) { bp.origShow = (Boolean) F_SHOWMODEL.get(el.pivot); F_SHOWMODEL.set(el.pivot, false); }
            st.baked.add(bp);
            bakedCount++;
            hiddenCount++;
        }
        st.merged = true;
        log("INFO", "merged " + renderer.getClass().getSimpleName() + ": 部件 " + parts.size() + "->" + (parts.size() - hiddenCount)
                + " (并入 " + bakedCount + ", 丢弃隐形关节 " + droppedCount + ", 消除枢轴 " + st.eliminated.size() + ")");
        if (!mergeAnnounced) {
            mergeAnnounced = true;
            chatL("modellite.chat.merge.on", "Model merge §aON§f (takes effect after %s frames, zero visual change; press O to return to size culling)", observeFrames);
        }
    }

    /** p 的子树中是否还有需要渲染的部件 (memoized DFS)。 */
    private boolean hasRenderedDesc(Object p, List<Object> parts, Map<Object, Boolean> renderedSelf, Map<Object, Boolean> memo) {
        Boolean m = memo.get(p);
        if (m != null) return m;
        memo.put(p, false);   // 环保护
        boolean r = false;
        List<?> kids = getChildren(p);
        if (kids != null) {
            for (Object c : kids) {
                Boolean rs = renderedSelf.get(c);
                if (rs == null) continue;
                if (rs || hasRenderedDesc(c, parts, renderedSelf, memo)) { r = true; break; }
            }
        }
        memo.put(p, r);
        return r;
    }

    /** 部件相对锚点的复合变换 {R(9), t(3)}; 链上有非零 offset 返回 null。 */
    private float[] composeToAnchor(Object s, RState st, Set<Object> anchors) {
        return composeFrom(s, st.curParent.get(s), st, anchors);
    }

    private float[] composeFrom(Object start, Object firstParent, RState st, Set<Object> anchors) {
        // 起始部件自身的局部变换
        float[] offS = readOff(start);
        if (offS != null && Math.abs(offS[0]) + Math.abs(offS[1]) + Math.abs(offS[2]) > 1e-6f) return null;
        float[] angS = readAng(start);
        if (angS == null) return null;
        float[] rotS = readRot(start);
        float[] R = eulerXYZ(angS[0], angS[1], angS[2]);
        float[] t = rotS.clone();
        // 向上叠加祖先 (锚点本身的变换在渲染时应用, 不并入)
        Object par = firstParent;
        int guard = 0;
        while (par != null && !anchors.contains(par) && guard++ < 100) {
            float[] off = readOff(par);
            if (off != null && Math.abs(off[0]) + Math.abs(off[1]) + Math.abs(off[2]) > 1e-6f) return null;
            float[] ang = readAng(par);
            if (ang == null) return null;
            float[] rot = readRot(par);
            float[] Rl = eulerXYZ(ang[0], ang[1], ang[2]);
            t = addVec(matVec(Rl, t), rot);
            R = matMul(Rl, R);
            par = st.curParent.get(par);
        }
        if (par == null) return null;   // 没找到锚点
        return new float[]{R[0], R[1], R[2], R[3], R[4], R[5], R[6], R[7], R[8], t[0], t[1], t[2]};
    }

    private List<Object> chainOf(Object s, RState st, Set<Object> anchors) {
        List<Object> chain = new ArrayList<>();
        Object cur = s;
        Object par = st.curParent.get(cur);
        int guard = 0;
        while (par != null && !anchors.contains(par) && guard++ < 100) {
            chain.add(cur);
            cur = par;
            par = st.curParent.get(cur);
        }
        chain.add(cur);
        return chain;
    }

    /** 自愈: 渲染前检查被合并部件角度, 变化则还原 (含链上受影响的所有部件)。
     *  每渲染器每帧一次 (模型共享), 无临时分配; 有变化时才走较贵的链式还原。 */
    private void selfHeal(RState st) {
        // 任何 baked 部件自身角度变化 -> 还原它 + 链上包含它的所有 baked
        boolean again = true;
        while (again) {
            again = false;
            for (int i = 0; i < st.baked.size(); i++) {
                Baked bp = st.baked.get(i);
                if (angChanged(bp.part, bp.recorded)) {
                    unBakeContaining(st, bp.part);
                    again = true;
                    break;   // 列表已变, 重新扫描
                }
            }
        }
        for (int i = st.eliminated.size() - 1; i >= 0; i--) {
            Eliminated el = st.eliminated.get(i);
            try {
                if (Math.abs(F_ROTX.getFloat(el.pivot)) + Math.abs(F_ROTY.getFloat(el.pivot))
                        + Math.abs(F_ROTZ.getFloat(el.pivot)) > 1e-6f) {
                    // 被消除枢轴出现角度 — 全量还原该渲染器 (罕见, 保正确性)
                    log("WARN", "eliminated pivot animated, full un-merge: " + st.partNames.get(el.pivot));
                    restoreMerge(st);
                    st.mergeFailed = true;
                    return;
                }
            } catch (Throwable ignored) {}
        }
        // 丢弃的隐形关节若带子部件 (枢轴), 其角度变化会影响子树 — 全量还原保正确
        for (int i = st.dropped.size() - 1; i >= 0; i--) {
            Object p = st.dropped.get(i)[0];
            List<?> kids = getChildren(p);
            if (kids == null || kids.isEmpty()) continue;
            float[] base = st.observe.get(p);
            if (base == null) continue;
            if (angChanged(p, base)) {
                log("WARN", "dropped pivot animated, full un-merge: " + st.partNames.get(p));
                restoreMerge(st);
                st.mergeFailed = true;
                return;
            }
        }
    }

    private void unBakeContaining(RState st, Object changedPart) {
        for (int i = st.baked.size() - 1; i >= 0; i--) {
            Baked bp = st.baked.get(i);
            if (bp.part == changedPart || bp.chain.contains(changedPart)) {
                unBake(st, bp);   // 内部从 st.baked 移除; 倒序遍历安全
            }
        }
    }

    private void unBake(RState st, Baked bp) {
        try {
            float[] iR = transpose3(bp.R);
            float[] it = negVec(matVec(iR, bp.t));
            List<Object> anchorCubes = getCubes(bp.anchor);
            List<Object> partCubes = getCubes(bp.part);
            if (anchorCubes != null && partCubes != null) {
                // 盒子对象仍在 anchor 的 cubeList 里 (bake 时 addAll + boxes.clear)
                for (Object b : new ArrayList<>(anchorCubes)) {
                    if (containsBox(bp.boxes, b)) {
                        transformBox(b, iR, it);
                        anchorCubes.remove(b);
                        partCubes.add(b);
                    }
                }
            }
            if (F_SHOWMODEL != null) F_SHOWMODEL.set(bp.part, bp.origShow);
            if (F_COMPILED != null) { F_COMPILED.set(bp.part, false); F_COMPILED.set(bp.anchor, false); }
            st.changed.add(bp.part);
        } catch (Throwable t) {
            log("ERROR", "unBake failed: " + t);
        }
        st.baked.remove(bp);
    }

    private boolean containsBox(List<Object> boxes, Object b) {
        for (Object x : boxes) if (x == b) return true;
        return false;
    }

    /** 全量还原合并 (模式切换 / 紧急回退)。 */
    private void restoreMerge(RState st) {
        // 1) 全部 un-bake
        for (Baked bp : new ArrayList<>(st.baked)) unBake(st, bp);
        // 2) LIFO 撤销枢轴消除
        for (int i = st.eliminated.size() - 1; i >= 0; i--) {
            Eliminated el = st.eliminated.get(i);
            try {
                for (Object c : el.children) {
                    Object cp = st.curParent.get(c);
                    List<?> cpl = cp == null ? null : getChildren(cp);
                    if (cpl != null) cpl.remove(c);
                    addChild(el.pivot, c);
                    float[] orig = el.childRotBackup.get(c);
                    if (orig != null) writeRot(c, orig[0], orig[1], orig[2]);
                    st.curParent.put(c, el.pivot);
                }
                if (el.realParent != null) addChild(el.realParent, el.pivot);
            } catch (Throwable t) {
                log("ERROR", "un-eliminate failed: " + t);
            }
        }
        // 3) 丢弃的隐形关节还原 (d = {part, origShow})
        for (Object[] d : st.dropped) {
            Object part = d[0];
            if (F_SHOWMODEL != null && d[1] instanceof Boolean) {
                try { F_SHOWMODEL.set(part, d[1]); } catch (Exception ignored) {}
            }
            List<Object> cubes = st.cubeBackup.get(part);
            if (cubes != null) {
                List<Object> live = getCubes(part);
                if (live != null) { live.clear(); live.addAll(cubes); }
                if (F_COMPILED != null) { try { F_COMPILED.set(part, false); } catch (Exception ignored) {} }
            }
        }
        // 4) rotPoint 还原
        for (Map.Entry<Object, float[]> en : st.rotBackup.entrySet()) {
            float[] r = en.getValue();
            writeRot(en.getKey(), r[0], r[1], r[2]);
        }
        // 5) 兜底: 所有部件强制重编译 display list, 清除任何残留状态
        if (F_COMPILED != null) {
            for (Object p : st.allParts) {
                try { F_COMPILED.set(p, false); } catch (Exception ignored) {}
            }
        }
        boolean restored = !st.baked.isEmpty() || !st.eliminated.isEmpty() || !st.dropped.isEmpty() || !st.rotBackup.isEmpty();
        st.baked.clear();
        st.eliminated.clear();
        st.dropped.clear();
        st.rotBackup.clear();
        st.curParent.clear();
        st.observe.clear();
        st.changed.clear();
        st.frames = 0;
        st.merged = false;
        if (restored) log("DEBUG", "merge restored");   // 无合并内容时静默 (reloadAll 每渲染器调一次, 否则刷屏)
    }

    // ================= LOD (P 键, 仅尺寸剔除模式) =================

    private void applyLod(Object renderer, Object entity, RState st) {
        List<LodPart> cache = st.lodCache.get(renderer);
        if (cache == null || cache.isEmpty()) {
            buildLodCache(renderer, st);
            cache = st.lodCache.get(renderer);
            if (cache == null || cache.isEmpty()) return;
        }
        try {
            if (posXF == null) initPosFields(entity);
            if (posXF == null) return;
            Object player = player();
            if (player == null) return;
            double dx = posXF.getDouble(entity) - posXF.getDouble(player);
            double dy = posYF.getDouble(entity) - posYF.getDouble(player);
            double dz = posZF.getDouble(entity) - posZF.getDouble(player);
            double d2 = dx * dx + dy * dy + dz * dz;
            double far2 = lodDistance * lodDistance;
            double near2 = (lodDistance - lodHysteresis) * (lodDistance - lodHysteresis);
            Boolean far = st.lodFar.get(renderer);
            if (far == null) far = Boolean.FALSE;
            if (!far && d2 > far2) {
                st.lodFar.put(renderer, Boolean.TRUE);
                List<LodPart> hidden = new ArrayList<>();
                for (LodPart lp : cache) {
                    try {
                        if (lp.showF.getBoolean(lp.part)) {
                            // 子树安全: 有子部件的清空盒子
                            List<?> kids = getChildren(lp.part);
                            if (kids != null && !kids.isEmpty()) {
                                List<Object> cubes = getCubes(lp.part);
                                if (cubes != null && !cubes.isEmpty()) {
                                    st.lodCubeBackup.put(lp.part, new ArrayList<Object>(cubes));
                                    cubes.clear();
                                    if (F_COMPILED != null) F_COMPILED.set(lp.part, false);
                                }
                            } else {
                                lp.showF.set(lp.part, false);
                            }
                            hidden.add(lp);
                        }
                    } catch (Exception ignored) {}
                }
                if (!hidden.isEmpty()) st.lodHidden.put(renderer, hidden);
            } else if (far && d2 < near2) {
                st.lodFar.put(renderer, Boolean.FALSE);
                restoreLod(renderer, st);
            }
        } catch (Throwable ignored) {}
    }

    private void restoreLod(Object renderer, RState st) {
        List<LodPart> hidden = st.lodHidden.remove(renderer);
        if (hidden == null) return;
        for (LodPart lp : hidden) {
            try { lp.showF.set(lp.part, lp.origShow); } catch (Exception ignored) {}
            List<Object> cubes = st.lodCubeBackup.remove(lp.part);
            if (cubes != null) {
                List<Object> live = getCubes(lp.part);
                if (live != null) { live.clear(); live.addAll(cubes); }
                if (F_COMPILED != null) { try { F_COMPILED.set(lp.part, false); } catch (Exception ignored) {} }
            }
        }
    }

    private void buildLodCache(Object renderer, RState st) {
        if (st.lodCache.containsKey(renderer)) return;
        Field mainModelF = field(renderer.getClass(), "field_77045_g", "mainModel");
        if (mainModelF == null) return;
        try {
            Object mainModel = mainModelF.get(renderer);
            if (mainModel == null || (!allEntities && !prefixEnabled(mainModel.getClass().getName()))) return;
            List<LodPart> list = new ArrayList<>();
            collectLodParts(mainModel, st, list);
            for (Class<?> k = renderer.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                for (Field f : k.getDeclaredFields()) {
                    if (f.getType().isPrimitive() || f.getType() == String.class) continue;
                    try { f.setAccessible(true); } catch (Exception ignored) { continue; }
                    Object v;
                    try { v = f.get(renderer); } catch (Exception ignored) { continue; }
                    if (v == null || v == mainModel || !(v instanceof ModelBase)) continue;
                    if (!allEntities && !prefixEnabled(v.getClass().getName())) continue;
                    collectLodParts(v, st, list);
                }
            }
            st.lodCache.put(renderer, list);
        } catch (Throwable ignored) {}
    }

    private void collectLodParts(Object model, RState st, List<LodPart> out) {
        for (Class<?> k = model.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (f.getType() != ModelRenderer.class) continue;
                try { f.setAccessible(true); } catch (Exception ignored) { continue; }
                Object part;
                try { part = f.get(model); } catch (Exception ignored) { continue; }
                if (part == null) continue;
                String name = f.getName().toLowerCase();
                if (matches(name, neverHide)) continue;
                if (st.cubeBackup.containsKey(part) || st.showBackup.containsKey(part)) continue;
                if (F_SHOWMODEL == null) continue;
                Integer mx = maxDim(part);
                if (mx == null || mx >= lodKeepMinDim) continue;
                try {
                    out.add(new LodPart(part, F_SHOWMODEL, mx, (Boolean) F_SHOWMODEL.get(part)));
                } catch (Exception ignored) {}
            }
        }
    }

    // ================= Billboard (Ctrl+O 距离 / Ctrl+Shift+O 质量) =================

    private int viewsForQuality() {
        switch (billboardQuality) {
            case 1: case 2: case 3: return 1;   // q1/q2 纯色档单纹理, q3 单视角
            case 4: return 2;
            case 5: case 7: return 4;
            case 6: case 8: case 9: case 10: return 8;
            default: return 2;   // 质量 0 不绘制, 视角数无意义
        }
    }

    /** 纯色档种类: 1=纯色块, 2=纯色剪影, 0=普通视角贴图 (供换档时判断是否需要重烘)。 */
    private int flatKind() {
        return billboardQuality <= 2 ? billboardQuality : 0;
    }

    /** 动态档每视角刷新间隔 (ms): 7=500 (4 视角全周期 2s) / 8=250 (5 tick) / 9=50 (1 tick) / 10=50 高清; 0=静态/纯色档不刷新。 */
    private long refreshIntervalMs() {
        switch (billboardQuality) {
            case 7: return 500L;
            case 8: return 250L;
            case 9: case 10: return 50L;
            default: return 0L;
        }
    }

    /** LWJGL 2 的 glGetInteger(pname) 无缓冲重载内部只分配 4 元素缓冲, 而它对任何查询都强制 16 元素 -> 必抛异常。
     *  统一用 16 元素直接缓冲查询。 */
    private static final IntBuffer QUERY_BUF = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asIntBuffer();
    private static final IntBuffer VP_BUF = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asIntBuffer();
    private static final FloatBuffer CC_BUF = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private static final FloatBuffer TM_BUF = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private static final FloatBuffer STATEF_BUF = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()).asFloatBuffer();
    // 全局共享烘焙 FBO (所有渲染器共用一个 128x128 scratch target; 帧末统一一次会话处理所有重烘, 摊平 FBO 切换开销)
    private static int gFbo, gRbo, gColorTex;
    private static final java.util.ArrayList<Object[]> bbQueue = new ArrayList<>();   // {st, renderer, entity, skin, set, view, partial, bakeModel?}
    /** 每帧烘焙时间预算 (纳秒): 即时首烘 + 异步精测 + 动态刷新共享, 超出顺延下一帧
     *  (替代旧版「整套同步烘焙」—— 新生物卡 0.x s / P 键重载卡 2-3s 的根源)。 */
    private static final long BAKE_BUDGET_NS = 5_000_000L;
    /** 异步整套烘焙队列 (新生物首烘精测 / 90s 周期重测): 每步 1 次烘焙, 按预算分帧推进。 */
    private static final java.util.ArrayList<PendingBake> pendingBakes = new ArrayList<>();
    /** 本帧已用烘焙时间 (即时首烘在 Pre 事件里累计; 帧末队列只用剩余预算)。Phase.START 清零。 */
    private long frameBakeNs = 0;
    private long lastEvictFrame = 0;
    private int pendingCursor = 0;   // 异步精测轮转游标 (跨帧记住位置, 公平推进 —— 旧版每帧从 0 重扫 = 后面的 pending 饥饿)
    /** 动态档整套重测周期 (ms): 首烘窗口会随模型状态漂移失效 (姿态/体型变化), 而动态刷新只重烘
     *  视角不重测 —— 旧窗口烘出的空 sprite = 实体隐形且永不自愈 (鹦鹉飞起消失的次生风险)。 */
    private static final long RE_MEASURE_MS = 90000L;
    /** 本帧画过 billboard 的皮肤数 (动态刷新间隔自适应用, onRenderTick START 清零)。 */
    private int frameActiveSets = 0;
    /** 当前烘焙的模型覆盖 (Lycanites RenderCreature 等每帧换 mainModel 的渲染器):
     *  非空时 bakeOnce 只烘这个模型。渲染线程串行, 调用方设完即用/用完置空。 */
    private Object bakeModelOverride = null;
    // FBO 会话状态 (仅渲染线程)
    private boolean sesActive;
    private int sesPrevFbo, sesPrevMatrixMode;
    private int[] sesVp;
    private boolean sesWasBlend, sesWasCull, sesWasFog;

    private static int glGetInt(int pname) {
        QUERY_BUF.clear();
        GL11.glGetInteger(pname, QUERY_BUF);
        return QUERY_BUF.get(0);
    }

    /** 返回 true = 已取消原渲染并画了 billboard (或质量 0 直接隐形)。 */
    private boolean handleBillboard(RenderLivingEvent.Pre e, Object renderer, RState st) throws Exception {
        Object entity = e.getEntity();
        if (entity == null) return false;
        if (entity instanceof net.minecraft.entity.player.EntityPlayer) return false;   // 玩家: 名字牌/皮肤层/第一人称, 不 billboard
        if (F_ROTYAW == null || F_HURT == null || F_WIDTH == null || F_HEIGHT == null || F_TICKS == null
                || F_LIMBSWING == null || F_LIMBAMT == null || F_RENDERYAW == null || F_HEADYAW == null || F_PITCH == null)
            return false;
        if (M_ISINVISIBLE != null && (Boolean) M_ISINVISIBLE.invoke(entity)) return false;
        if (posXF == null) initPosFields(entity);
        if (posXF == null) return false;
        Object player = player();
        if (player == null) return false;
        double dx = posXF.getDouble(entity) - posXF.getDouble(player);
        double dy = posYF.getDouble(entity) - posYF.getDouble(player);
        double dz = posZF.getDouble(entity) - posZF.getDouble(player);
        if (billboardDistance > 0 && dx * dx + dy * dy + dz * dz <= billboardDistance * billboardDistance)
            return false;   // 距离档 >0 时, 档内走真模型; 0 = 始终 billboard
        if (billboardQuality <= 0) { e.setCanceled(true); return true; }   // 纯隐形: 只需取消, 不依赖 GL
        // 烘焙失败/未就绪 (空剪影/瞬态) 时【不】取消 Pre: 本帧走原版 3D 兜底。
        // 旧版先取消后烘焙, 失败帧实体直接消失 = 「一直闪烁」的真因
        if (!drawBillboard(e, entity, renderer, st)) return false;
        e.setCanceled(true);
        st.bbFailStreak = 0;   // 成功画出一帧: 重置异常退避
        return true;
    }

    /** 画 billboard (含首烘/动态刷新/伴随)。返回 false = 本帧没画出来 (调用方放行原版 3D)。 */
    private boolean drawBillboard(RenderLivingEvent.Pre e, Object entity, Object renderer, RState st) throws Exception {
        int need = viewsForQuality() + (billboardQuality >= 6 ? 2 : 0);   // q6 起附加顶/底视图
        float partial = e.getPartialRenderTick();
        ResourceLocation skin = resolveSkin(renderer, entity, st);
        if (skin == null) { st.bbFailed = true; st.bbRetryFrame = clientFrame + 600; return false; }
        long eq = billboardQuality <= 2 ? 0L : eqKey(entity);   // 纯色档不含层, 无需按装备分变体
        long key = cacheKey(skin, eq);
        BakedSet set = st.bbSets.get(key);
        bakeModelOverride = st.modelSwaps ? freshBakeModel(st, renderer) : null;   // Pre 时 mainModel = 本实体的模型 (异步路径在 enqueue 时捕获)
        if (set == null || set.tex.length != need || set.flatKind != flatKind()) {
            if (billboardQuality >= 3) {
                // v1.11.6 即时首烘: 碰撞箱/已测窗口 + 只烘玩家当前可见的 1 个视角 (1 次烘焙, 无卡顿),
                // 完整测量 + 其余视角由 PendingBake 按帧预算补齐。旧版在这里同步跑 38 次烘焙
                // = 新生物卡 0.x s / P 键重载卡 2-3s 的根源。预算耗尽时本帧原版 3D, 下一帧再即时烘
                if (frameBakeNs >= BAKE_BUDGET_NS) return false;
                long t0 = System.nanoTime();
                set = bakeInstant(entity, renderer, st, skin, key, need, partial);
                frameBakeNs += System.nanoTime() - t0;
                if (set == null) return false;   // 空测量/异常: 已设退避, 本帧原版 3D 兜底
            } else {
                bakeSet(entity, renderer, st, skin, key, eq, need, partial);   // q1/q2 纯色档: 无测量, 同步便宜
                set = st.bbSets.get(key);
                if (set == null) return false;
            }
        } else if (refreshIntervalMs() > 0 && set.bornMs + RE_MEASURE_MS < System.currentTimeMillis()) {
            // 90s 周期重测 → 异步 (v1.11.5 同步整套重烘 = 每 90s 卡一帧); 旧套继续画, 精测完原子替换
            if (!isPending(st, key)) enqueuePending(st, entity, renderer, skin, key, need, partial);
        } else {
            refreshIfNeeded(entity, renderer, st, partial, key, refreshIntervalMs());
        }
        set.lastDrawFrame = clientFrame;
        set.lastDrawMs = System.currentTimeMillis();
        frameActiveSets++;   // 本帧画过的皮肤数 (动态刷新限流)
        // 按实体相对玩家的水平朝向选视角。烘焙: 视角 i 显示模型空间 (sin(i*step),0,cos(i*step)) 朝向的面;
        // 游戏内 applyRotations = rotate(180-renderYawOffset), 推得可见面 = (sin(pyaw-eyaw),0,cos(pyaw-eyaw)) -> v*step = pyaw-eyaw
        // 纯色档 (flatKind>0) 与观察方向无关, 固定第 0 张; vertical 档 |pitch|>45° 切顶/底视图
        Object player = player();
        float pyaw = player != null ? F_ROTYAW.getFloat(player) : 0f;
        float ppitch = player != null ? F_PITCH.getFloat(player) : 0f;   // 相机俯仰 (MC: 正=低头)
        float eyaw = F_RENDERYAW.getFloat(entity);   // renderYawOffset (body yaw), 不是 rotationYaw
        int idx = idealViewIndex(set.tex.length, set.vertical, entity, player);
        int drawIdx = idx;
        if (set.flatKind == 0 && !set.hasView(idx)) {
            drawIdx = set.nearestBaked(idx);   // 该视角还没烘出来 (即时套/精测中): 先用最近的已烘视角顶着
            set.wantedView = idx;              // 异步精测优先补玩家正在看的视角
        }
        // 虚影区分 (衍生种 kirin/heblu 的 RenderCosmical): clone 实体 (cloneC=true, 原版 alpha 0.5 + 1.2x)
        // 画半透明放大 quad 与本体区分
        boolean clone = isCloneEntity(entity);
        float alpha = 1f, scale = 1f;
        if (clone) { alpha = 0.65f; scale = 1.2f; }
        float hurt = F_HURT.getFloat(entity);
        drawBillboardSet(set, drawIdx, e.getX() + set.offX, e.getY() + set.offY, e.getZ() + set.offZ,
                alpha, scale, pyaw, ppitch, eyaw, hurt > 0);
        // 附身虚影 (shadowStatus=true, 原版 doRenderCosmical 以 alpha=shadowDamageR 叠加 1.2x
        // mainbody 模型): billboard 下复刻为同一张贴图的 1.2x 半透明 quad。分离时 shadowStatus=false
        // 不画 (虚影由 clone 实体自己的 billboard 呈现), 附身时 2D 虚影叠在本体 sprite 上
        if (!clone && M_GETSHADOWSTATUS != null && F_SHADOWR != null) {
            try {
                if ((Boolean) M_GETSHADOWSTATUS.invoke(entity)) {
                    float sa = F_SHADOWR.getFloat(entity);
                    if (sa > 0.01f) drawBillboardSet(set, drawIdx, e.getX() + set.offX, e.getY() + set.offY, e.getZ() + set.offZ,
                            sa, 1.2f, pyaw, ppitch, eyaw, false);
                }
            } catch (Throwable ignored) {}
        }
        // 伴随部件实体自己的 billboard (花蕊/触手): 独立 sprite 在伴随实体自己的位置, 保持自身大小
        // (并入父实体 sprite 会把 1-2 格的花蕊缩到几个像素看不见)
        bakeModelOverride = null;   // 伴随渲染器 (RenderEntityBodyModel) 不换模型, 不能继承父实体的覆盖
        Object[] compCacheEnt = compCache.get(entity);
        List<?> compPairs = compCacheEnt == null ? null : (List<?>) compCacheEnt[0];
        if (compPairs != null && !compPairs.isEmpty() && posXF != null) {
            for (int i = 0; i < compPairs.size(); i++) {
                Object[] pair = (Object[]) compPairs.get(i);
                Object comp = pair[0], compRenderer = pair[1];
                try {
                    if (F_ISDEAD.getBoolean(comp)) continue;
                    RState cst = compStates.get(comp);   // 伴随各自的 billboard 状态 (v1.11.0 前共享渲染器状态会串模型)
                    if (cst == null) continue;
                    ResourceLocation cskin = modelSkin(compRenderer, comp, cst);
                    if (cskin == null) continue;
                    long ckey = cacheKey(cskin, 0L);   // 伴随实体非 Living, 无装备
                    BakedSet cset = cst.bbSets.get(ckey);
                    if (cset == null || cset.tex.length != need || cset.flatKind != flatKind()) continue;
                    cset.lastDrawFrame = clientFrame;
                    cset.lastDrawMs = System.currentTimeMillis();
                    frameActiveSets++;
                    // Pre 事件的矩阵空间是相机相对坐标 (父实体用 e.getX()); 伴随 quad 位置 = 父渲染坐标 + 二者世界差
                    // + 伴随自己 set 的取景偏移 (与父实体 e.getX()+set.offX 同构)。F_HURT 解析自 EntityLivingBase,
                    // 伴随实体读不了 -> 用它自带的 hurtTime 字段。父实体静止 (调度柱), 无插值误差
                    boolean churt = F_BM_HURT != null && F_BM_HURT.getInt(comp) > 0;
                    drawBillboardSet(cset, idx,
                            e.getX() + (float) (posXF.getDouble(comp) - posXF.getDouble(entity)) + cset.offX,
                            e.getY() + (float) (posYF.getDouble(comp) - posYF.getDouble(entity)) + cset.offY,
                            e.getZ() + (float) (posZF.getDouble(comp) - posZF.getDouble(entity)) + cset.offZ,
                            1f, 1f, pyaw, ppitch, eyaw, churt);
                } catch (Throwable ignored) {}
            }
        }
        return true;
    }

    /** 画一张 billboard quad (含 GL 状态保存/恢复)。hurt: 受击红闪; alpha<1 走混合。 */
    private void drawBillboardSet(BakedSet set, int idx, double x, double y, double z,
                                  float alpha, float scale, float pyaw, float ppitch, float eyaw, boolean hurt) throws Exception {
        float h1 = set.quadW * scale, h2 = set.quadH * scale;
        int nh = set.vertical ? set.tex.length - 2 : set.tex.length;
        // 保存真实状态 (入口处缓存 == 真实值), 恢复也走 GST 保持缓存同步
        boolean wasLighting = GL11.glIsEnabled(GL11.GL_LIGHTING);
        boolean wasBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean wasCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean wasAlpha = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
        int prevActive = glGetInt(GL13.GL_ACTIVE_TEXTURE);
        gst(G_SETACTIVETEX, GL13.GL_TEXTURE0);
        int prevTex = glGetInt(GL11.GL_TEXTURE_BINDING_2D);   // 单元 0 的绑定 (入口可能在别的单元)
        STATEF_BUF.clear();
        GL11.glGetFloat(GL11.GL_CURRENT_COLOR, STATEF_BUF);   // 残留颜色会染给后续渲染 (受击红/克隆半透明 -> 路径点等闪烁)
        float prevCr = STATEF_BUF.get(0), prevCg = STATEF_BUF.get(1), prevCb = STATEF_BUF.get(2), prevCa = STATEF_BUF.get(3);
        STATEF_BUF.clear();
        GL11.glGetFloat(GL11.GL_ALPHA_TEST_REF, STATEF_BUF);
        float prevAlphaRef = STATEF_BUF.get(0);
        QUERY_BUF.clear();
        GL11.glGetInteger(GL11.GL_ALPHA_TEST_FUNC, QUERY_BUF);
        int prevAlphaFunc = QUERY_BUF.get(0);
        int[] prevBlend = new int[4];
        int[] blendPnames = {GL14.GL_BLEND_SRC_RGB, GL14.GL_BLEND_DST_RGB, GL14.GL_BLEND_SRC_ALPHA, GL14.GL_BLEND_DST_ALPHA};
        for (int i = 0; i < 4; i++) {
            QUERY_BUF.clear();
            GL11.glGetInteger(blendPnames[i], QUERY_BUF);
            prevBlend[i] = QUERY_BUF.get(0);
        }
        gst(G_PUSHMATRIX);
        try {
            gst(G_SETACTIVETEX, GL13.GL_TEXTURE0);
            gst(G_ENABLETEX2D);                  // 单元 0 绑 billboard 贴图; 单元 1 的 lightmap 由 EntityRenderer.enableLightmap 每帧绑定, RenderManager 已设好本实体坐标
            gst(G_DISABLELIGHT);                 // 明暗已烘进贴图, 只留 lightmap 亮度
            gst(G_ENABLEALPHA);
            gst(G_ALPHAFUNC, GL11.GL_GREATER, 0.02f);
            if (set.translucent || alpha < 1f) {
                gst(G_ENABLEBLEND);   // 半透明 sprite (怨灵身体/史莱姆) 或半透明 quad (虚影/克隆) 才开混合,
                                      // 且显式设标准混合函数 (残留的 blendFunc 会把不透明贴图混成半透明)
                gst(G_BLENDFUNC, GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
            } else {
                gst(G_DISABLEBLEND);   // 不透明 sprite 关混合: 无论 GL 状态被残留污染成什么样都不会画成半透明
            }
            gst(G_DISABLECULL);                  // billboard 正对相机, 双面保险
            gst(G_BINDTEX, set.tex[idx]);
            if (hurt) gst(G_COLOR, 1f, 0.35f, 0.35f, alpha);   // 受击红闪
            else gst(G_COLOR, 1f, 1f, 1f, alpha);
            GL11.glTranslatef((float) x, (float) y, (float) z);
            GL11.glRotatef(180f - pyaw, 0f, 1f, 0f);   // 水平对准相机 (MC yaw: look=(-sin,0,cos), 法线需 = -look)
            GL11.glRotatef(-ppitch, 1f, 0f, 0f);       // 俯仰对准: 顶点先绕 X 转 -pitch 再绕 Y 转 yaw, 法线=(sinθcosp, sinp, -cosθcosp) 恒指相机, 垂直上下看也可见
            if (set.flatKind == 0 && set.vertical && idx >= nh) {
                // 顶/底视图滚转对齐: 贴图朝向随实体 yaw + 玩家 yaw 旋转 (推导: 顶视烘培 texture-up=模型背面,
                // 屏幕上模型朝向需 = 世界朝向; 底视图镜像取反)。近似: pitch 45°~90° 之间
                GL11.glRotatef(idx == nh ? pyaw + eyaw : -(pyaw + eyaw), 0f, 0f, 1f);
            }
            GL11.glBegin(GL11.GL_QUADS);
            GL11.glTexCoord2f(0f, 0f); GL11.glVertex3f(-h1, -h2, 0f);
            GL11.glTexCoord2f(1f, 0f); GL11.glVertex3f( h1, -h2, 0f);
            GL11.glTexCoord2f(1f, 1f); GL11.glVertex3f( h1,  h2, 0f);
            GL11.glTexCoord2f(0f, 1f); GL11.glVertex3f(-h1,  h2, 0f);
            GL11.glEnd();
        } finally {
            gst(G_POPMATRIX);
            gst(G_SETACTIVETEX, GL13.GL_TEXTURE0);
            gst(G_BINDTEX, prevTex);
            gst(G_SETACTIVETEX, prevActive);
            gst(G_COLOR, prevCr, prevCg, prevCb, prevCa);   // 还原真实颜色 (染红/半透明不外泄)
            if (wasAlpha) gst(G_ENABLEALPHA); else gst(G_DISABLEALPHA);
            gst(G_ALPHAFUNC, prevAlphaFunc, prevAlphaRef);
            gst(G_BLENDFUNC, prevBlend[0], prevBlend[1], prevBlend[2], prevBlend[3]);
            if (wasCull) gst(G_ENABLECULL);
            if (wasBlend) gst(G_ENABLEBLEND); else gst(G_DISABLEBLEND);   // 我们总开混合: 原本关闭时必须显式还原
            if (wasLighting) gst(G_ENABLELIGHT); else gst(G_DISABLELIGHT);
        }
    }

    /** 同步整套烘焙 (q1/q2 纯色档 + 伴随实体): 小模型/无测量, 直接烘完。普通实体走 bakeInstant+PendingBake。 */
    private void bakeSet(Object entity, Object renderer, RState st, ResourceLocation skin, long key, long eq, int n, float partial) throws Exception {
        gst(G_SETACTIVETEX, GL13.GL_TEXTURE0);   // 参数绑定必须在单元 0
        int prevTex = glGetInt(GL11.GL_TEXTURE_BINDING_2D);   // 必须在首次绑定前读 (measureSilhouette 会换绑定)
        if (billboardQuality == 1) {   // 纯色块: 碰撞箱矩形 + 皮肤均色, 连剪影测量和 FBO 都不做
            bakeFlatSet(entity, renderer, st, skin, key, prevTex);
            return;
        }
        if (st.bbSize <= 0) {
            measureSilhouette(entity, renderer, st, skin);
            if (st.bbFailed) return;   // 空剪影/溢出: 已设短冷却, 冷却期走原版 3D (瞬态空测量可恢复)
            if (st.bbSize <= 0) return;   // 兜底: 绝不用 bbSize<=0 烘焙 (负 half 会烘出镜像垃圾贴图)
        }
        if (billboardQuality == 2) {   // 纯色剪影: 4 视角并集轮廓 + 皮肤均色, 无视角贴图
            bakeFlatSet(entity, renderer, st, skin, key, prevTex);
            return;
        }
        boolean firstSet = st.bbSets.isEmpty();
        boolean vertical = billboardQuality >= 6;   // q6 起附加顶视图 (+90°) / 底视图 (-90°) 采样
        int total = n;                              // n 已含 vertical 的附加 2 张 (drawBillboard 传入的 need)
        int nh = vertical ? total - 2 : total;
        int res = bakeRes(st.bbSize);               // 自适应分辨率: 大模型 (调度柱 12m) 不再丢 1px 细部
        int[] tex = allocBbTex(total);
        boolean animate = billboardQuality >= 7;   // 静态档 (q3-q6) 用静息姿态, 动态档 (q7-q9) 首烘即带动画
        if (!beginFboSession()) { st.bbFailed = true; return; }
        try {
            for (int i = 0; i < total; i++) {
                float vd = i < nh ? i * (360f / nh) : 0f;
                float ve = (vertical && i == nh) ? 90f : (vertical && i == nh + 1) ? -90f : 0f;
                bakeOnce(st, entity, renderer, st.bbSize * 0.5f, st.bbCX, st.bbCY, st.bbCZ, vd, ve, animate, partial, tex[i], skin, null, res, null, null);
                if (DEBUG_BAKE_DUMP || st.compDumpPending) dumpBake(renderer, skin, vd, res);   // 首次并入伴随模型后导出 sprite 诊断花蕊可见性
            }
            st.compDumpPending = false;
        } finally {
            endFboSession();
        }
        BakedSet ns = new BakedSet(skin, key, tex, 0, vertical, res, st.bbSize * 0.5f, st.bbSize * 0.5f, st.bbCX, st.bbCY, st.bbCZ);
        ns.translucent = scanTranslucent(tex[0], res);   // sprite 是否含中间 alpha (决定绘制时开不开混合)
        ns.nextRefreshMs = System.currentTimeMillis() + refreshIntervalMs();   // 首烘后隔一个间隔再开始动态刷新
        putBakedSet(st, ns);
        gst(G_BINDTEX, prevTex);
        log("DEBUG", "billboard baked " + renderer.getClass().getSimpleName() + " [" + skin + "]: " + n + " 视角, quad "
                + String.format("%.1f", st.bbSize) + "m, 中心 (" + String.format("%.1f", st.bbCX) + ","
                + String.format("%.1f", st.bbCY) + "," + String.format("%.1f", st.bbCZ) + ")");
    }

    // ================= 异步整套烘焙 (即时首烘 + 分帧精测, v1.11.6) =================

    /** 分配 n 张 billboard 纹理 (LINEAR + CLAMP; 走 GST 保持绑定缓存同步)。 */
    private int[] allocBbTex(int n) {
        int[] tex = new int[n];
        for (int i = 0; i < n; i++) {
            tex[i] = GL11.glGenTextures();
            gst(G_BINDTEX, tex[i]);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_CLAMP);
        }
        return tex;
    }

    /** 放入整套纹理并原子替换旧套; 装备变体上限 24 套 (随机盔甲组合可能很多, 淘汰最早烘的)。 */
    private void putBakedSet(RState st, BakedSet ns) {
        BakedSet old = st.bbSets.put(ns.cacheKey, ns);
        deleteBbTex(old == null ? null : old.tex);
        while (st.bbSets.size() > 24) {
            java.util.Iterator<Map.Entry<Long, BakedSet>> it = st.bbSets.entrySet().iterator();
            if (!it.hasNext()) break;
            deleteBbTex(it.next().getValue().tex);
            it.remove();
        }
    }

    /** 即时首烘 (2 次烘焙, 无卡顿): 第 1 烘用大窗口渲染并读回像素, 直接量出真实剪影窗口
     *  (碰撞箱对 SRP 模型普遍小 2-3 倍, 不能直接当取景); 第 2 烘用紧窗口烘出玩家当前可见的
     *  1 个视角 sprite。其余视角 + 多姿态精测由 PendingBake 分帧补齐 (wantedView 优先)。
     *  返回 null = 空测量/异常 (已设退避冷却, 本帧原版 3D 兜底)。 */
    private BakedSet bakeInstant(Object entity, Object renderer, RState st, ResourceLocation skin, long key, int need, float partial) throws Exception {
        float ew = F_WIDTH.getFloat(entity), eh = F_HEIGHT.getFloat(entity);
        boolean vertical = billboardQuality >= 6;
        boolean animate = billboardQuality >= 7;
        int idx = idealViewIndex(need, vertical, entity, player());
        int[] tex = null;
        int res = BB_RES;
        float cx = 0f, cy = 0f, size = 0f;
        if (!beginFboSession()) { st.bbFailed = true; return null; }
        try {
            // 第 1 烘: 大窗口 (与 measureSilhouette 初始窗口同款) 渲染 + 读回, 量出剪影窗口
            float w = Math.max(ew, eh) * 4f + 8f;
            ByteBuffer buf = ByteBuffer.allocateDirect(BB_RES * BB_RES * 4).order(ByteOrder.nativeOrder());
            int[] mm = {BB_RES, -1, BB_RES, -1};
            boolean framed = false;
            for (int attempt = 0; attempt < 3 && !framed; attempt++) {
                bakeOnce(st, entity, renderer, w * 0.5f, 0f, 0f, 0f, viewDegOf(idx, need, vertical), viewElevOf(idx, need, vertical),
                        animate, partial, -1, skin, buf, BB_RES, null, null);
                resetMm(mm);
                scanAlpha(buf, BB_RES, mm);
                if (mm[1] < 0) {   // 瞬态不可见: 退避后重试 (与空测量同款), 不留空套
                    if (st.bbEmptyLogged.add(skin)) log("INFO", "billboard: model renders empty (culled/transient state), vanilla fallback + retry: "
                            + renderer.getClass().getSimpleName());
                    st.bbEmptyStreak = Math.min(st.bbEmptyStreak + 1, 8);
                    st.bbFailed = true;
                    st.bbRetryFrame = clientFrame + Math.min(40 << Math.min(st.bbEmptyStreak - 1, 4), 600);
                    return null;
                }
                boolean edge = mm[0] <= 1 || mm[1] >= BB_RES - 2 || mm[2] <= 1 || mm[3] >= BB_RES - 2;
                float px = w / BB_RES;
                float mcx = (mm[0] + mm[1]) * 0.5f * px - w * 0.5f;
                float mcy = (mm[2] + mm[3]) * 0.5f * px - w * 0.5f;
                float ext = Math.max(mm[1] - mm[0], mm[3] - mm[2]) * 0.5f * px;
                if (edge) { w *= 2f; continue; }   // 模型超出大窗口: 加倍重测 (最多 2 次)
                float lim = Math.max(ew, eh);
                if (mcy < -1.5f || mcy > eh * 2.5f + 2f || Math.abs(mcx) > lim + 1f) {   // 中心离谱 = 瞬态, 回退碰撞箱
                    mcx = 0f; mcy = eh * 0.5f; ext = Math.max(ew, eh) * 0.5f;
                }
                cx = mcx; cy = mcy;
                size = ext * 2f * 1.25f + 0.05f;
                float floor = Math.max(ew, eh) * 1.05f;
                if (size < floor) {   // 剪影过小: 碰撞箱兜底 (防烘焙放大成碎片)
                    cx = 0f; cy = eh * 0.5f; size = Math.max(ew, eh) * 1.3f;
                }
                framed = true;
            }
            if (!framed) {   // 3 次加倍仍贴边 (模型远超碰撞箱): 用最后的大窗口兜底, 精测再修
                cx = 0f; cy = 0f; size = w;
            }
            // 第 2 烘: 紧窗口 sprite (玩家当前可见视角)
            res = bakeRes(size);
            tex = allocBbTex(need);
            bakeOnce(st, entity, renderer, size * 0.5f, cx, cy, 0f, viewDegOf(idx, need, vertical), viewElevOf(idx, need, vertical),
                    animate, partial, tex[idx], skin, null, res, null, null);
            if (framed) {
                st.bbCX = cx; st.bbCY = cy; st.bbCZ = 0f; st.bbSize = size;   // 即时窗口直接入 st (第二只同类实体起直接用)
            }
        } finally {
            endFboSession();
        }
        BakedSet ns = new BakedSet(skin, key, tex, 0, vertical, res, size * 0.5f, size * 0.5f, cx, cy, 0f);
        ns.translucent = scanTranslucent(tex[idx], res);
        ns.provisional = true;
        ns.bakedMask = 1L << idx;
        ns.wantedView = idx;
        putBakedSet(st, ns);
        enqueuePending(st, entity, renderer, skin, key, need, partial);
        log("DEBUG", "billboard instant " + renderer.getClass().getSimpleName() + " [" + skin + "]: v" + idx
                + " quad " + String.format("%.1f", size) + "m (精测分帧补齐)");
        return ns;
    }

    private void enqueuePending(RState st, Object entity, Object renderer, ResourceLocation skin, long key, int need, float partial) throws Exception {
        if (isPending(st, key)) return;
        pendingBakes.add(new PendingBake(st, entity, renderer, skin, key, need, partial,
                billboardQuality >= 6, billboardQuality >= 7, refreshIntervalMs() > 0,
                F_WIDTH.getFloat(entity), F_HEIGHT.getFloat(entity),
                st.modelSwaps ? freshBakeModel(st, renderer) : null));
    }

    private boolean isPending(RState st, long key) {
        for (PendingBake pb : pendingBakes) if (pb.st == st && pb.key == key) return true;
        return false;
    }

    private void clearPendingBakes() {
        for (PendingBake pb : pendingBakes) deleteBbTex(pb.tex);
        pendingBakes.clear();
    }

    /** 推进一步异步整套烘焙。返回 true = 已完成/放弃 (调用方移除)。 */
    private boolean stepPending(PendingBake pb) throws Exception {
        if (pb.stage == 0) return stepFillLive(pb);
        if (pb.stage == 1) return stepMeasure(pb);
        if (pb.stage == 2) return stepViews(pb);
        return true;
    }

    /** 阶段 0: 把即时套缺的视角补齐 (wantedView 优先) —— 玩家 1-2 秒内就能自由转身看各角度,
     *  多姿态精测 (阶段 1/2) 在后台慢慢来。即时套被替换/淘汰则直接进精测。 */
    private boolean stepFillLive(PendingBake pb) throws Exception {
        BakedSet live = pb.st.bbSets.get(pb.key);
        if (live == null || !live.provisional) { pb.stage = 1; return false; }   // 90s 重测场景 (旧套完整) 或已被替换
        int idx = -1;
        if (live.wantedView >= 0 && live.wantedView < live.tex.length && !live.hasView(live.wantedView)) idx = live.wantedView;
        else for (int i = 0; i < live.tex.length; i++) if (!live.hasView(i)) { idx = i; break; }
        if (idx < 0) { pb.stage = 1; return false; }   // 即时套视角全齐 → 精测
        bakeOnce(pb.st, pb.entity, pb.renderer, live.quadW, live.offX, live.offY, live.offZ,
                viewDegOf(idx, live.tex.length, live.vertical), viewElevOf(idx, live.tex.length, live.vertical),
                pb.animate, pb.partial, live.tex[idx], pb.skin, null, live.res, null, null);
        live.bakedMask |= 1L << idx;
        return false;
    }

    /** 测量状态机的一步 (1 次烘焙 + 读回扫描), 与 measureSilhouette 逐行同构。返回 false = 还没测完。 */
    private boolean stepMeasure(PendingBake pb) throws Exception {
        if (!pb.precheckDone) {   // 廉价预检 (静息姿态, 1 次烘焙): 模型完全不可见时 1 次就放弃
            pb.precheckDone = true;
            bakeOnce(pb.st, pb.entity, pb.renderer, pb.w * 0.5f, 0f, 0f, 0f, 0f, 0f, pb.dyn, 0f, -1, pb.skin, pb.buf, BB_RES, 0f, REST_POSE);
            scanAlpha(pb.buf, BB_RES, pb.mm);
            if (pb.mm[1] < 0) {   // 空剪影: 沿用末次好窗口继续烘视角, 否则退避放弃
                if (useLastGood(pb.st, pb.renderer, pb.skin, "empty measure")) { startViews(pb); return false; }
                return true;
            }
            return false;
        }
        float vd = pb.v == 1 ? 90f : 0f;           // 侧视: 投影 = (深度, 高度)
        float ve = pb.v == 2 ? 90f : 0f;           // 顶视: 投影 = (宽度, 深度)
        float[] poseOv = {0f, 1f, 75f * (pb.h == 1 ? 1f : pb.h == 2 ? -1f : 0f), 35f * (pb.h == 1 ? 1f : pb.h == 2 ? -1f : 0f)};
        Float ageShift = (float) (pb.p * 4);       // 相位采样: 覆盖 ~12tick 的快速摆动周期
        bakeOnce(pb.st, pb.entity, pb.renderer, pb.w * 0.5f, pb.v == 0 ? 0f : pb.cx, pb.v == 0 ? 0f : pb.cy, 0f,
                vd, ve, pb.dyn, 0f, -1, pb.skin, pb.buf, BB_RES, ageShift, poseOv);
        scanAlpha(pb.buf, BB_RES, pb.mm);
        pb.h++;
        if (pb.h < 3) return false;
        pb.h = 0;
        pb.p++;
        if (pb.p < 3) return false;   // phases = 3
        pb.p = 0;
        // 方向 v 完成: 收尾检查 (与 measureSilhouette 同构)
        if (pb.mm[1] < 0) {
            if (useLastGood(pb.st, pb.renderer, pb.skin, "empty measure")) { startViews(pb); return false; }
            return true;
        }
        if (pb.mm[0] <= 1 || pb.mm[1] >= BB_RES - 2 || pb.mm[2] <= 1 || pb.mm[3] >= BB_RES - 2) {
            pb.edge = true;   // 剪影贴边 = 溢出窗口, 加倍重测
        } else {
            float px = pb.w / BB_RES;
            if (pb.v == 0) {
                pb.cx = (pb.mm[0] + pb.mm[1]) * 0.5f * px - pb.w * 0.5f;
                pb.cy = (pb.mm[2] + pb.mm[3]) * 0.5f * px - pb.w * 0.5f;
                pb.maxExt = Math.max(pb.mm[1] - pb.mm[0], pb.mm[3] - pb.mm[2]) * 0.5f * px;
            } else {
                // 相对窗口中心的最大半径 (深度轴由此覆盖)
                pb.maxExt = Math.max(pb.maxExt, Math.max(Math.abs(pb.mm[0] - BB_RES * 0.5f), Math.abs(pb.mm[1] - BB_RES * 0.5f)) * px);
                pb.maxExt = Math.max(pb.maxExt, Math.max(Math.abs(pb.mm[2] - BB_RES * 0.5f), Math.abs(pb.mm[3] - BB_RES * 0.5f)) * px);
            }
        }
        pb.v++;
        if (pb.v < 3 && !pb.edge) { resetMm(pb.mm); return false; }
        return finishAttempt(pb);
    }

    private static void resetMm(int[] mm) { mm[0] = BB_RES; mm[1] = -1; mm[2] = BB_RES; mm[3] = -1; }

    /** 一个测量尝试收尾: 贴边加倍重测 / 剪影过小回退碰撞箱 / 合理性守卫 / 接受。返回 true = 放弃。 */
    private boolean finishAttempt(PendingBake pb) {
        if (pb.edge) {
            pb.attempt++;
            if (pb.attempt >= 4) {
                log("WARN", "billboard silhouette overflow: " + pb.renderer.getClass().getSimpleName()
                        + " (窗口加倍 4 次仍贴边, 模型远超碰撞箱)");
                pb.st.bbFailed = true;
                pb.st.bbRetryFrame = clientFrame + 600;   // 真溢出: 30s 长冷却 (重测代价高)
                return true;
            }
            pb.w *= 2f;
            pb.v = 0; pb.p = 0; pb.h = 0;
            pb.cx = 0f; pb.cy = 0f; pb.maxExt = 0f;
            pb.edge = false;
            pb.precheckDone = false;
            resetMm(pb.mm);
            return false;
        }
        float size = pb.maxExt * 2f * 1.25f + 0.05f;
        float floor = Math.max(pb.ew, pb.eh) * 1.05f;
        if (size < floor) {
            // 剪影可疑地小于碰撞箱 (测量瞬间大部分不可见): 回退碰撞箱窗口, 防烘焙放大成碎片
            if (pb.st.bbEmptyLogged.add(pb.skin)) {
                log("INFO", "billboard: silhouette " + String.format("%.1f", size) + "m < hitbox, fallback window: "
                        + pb.renderer.getClass().getSimpleName());
            }
            pb.cx = 0f;
            pb.cy = pb.eh * 0.5f;
            size = Math.max(pb.ew, pb.eh) * 1.3f;
        } else {
            float lim = Math.max(pb.ew, pb.eh);
            if (pb.cy < -1.5f || pb.cy > pb.eh * 2.5f + 2f || Math.abs(pb.cx) > lim + 1f) {
                if (pb.st.bbEmptyLogged.add(pb.skin)) {
                    log("INFO", "billboard: implausible silhouette center (transient model state), retry: "
                            + pb.renderer.getClass().getSimpleName());
                }
                pb.st.bbEmptyStreak = Math.min(pb.st.bbEmptyStreak + 1, 8);
                if (useLastGood(pb.st, pb.renderer, pb.skin, "implausible silhouette center")) { startViews(pb); return false; }
                pb.st.bbFailed = true;
                pb.st.bbRetryFrame = clientFrame + Math.min(40 << Math.min(pb.st.bbEmptyStreak - 1, 4), 600);
                return true;
            }
        }
        pb.st.bbCX = pb.cx;
        pb.st.bbCY = pb.cy;
        pb.st.bbCZ = 0f;
        pb.st.bbSize = size;
        pb.st.lgSize = size;   // 记录末次成功窗口 (重测失败时的兜底)
        pb.st.lgCX = pb.cx;
        pb.st.lgCY = pb.cy;
        pb.st.bbEmptyStreak = 0;   // 测量成功, 重置退避
        pb.st.bbEmptyLogged.remove(pb.skin);   // 测量成功, 重置空剪影日志限频
        startViews(pb);
        return false;
    }

    /** 进入视角烘焙阶段: 分配新套纹理, 捕获窗口 (不再读 st.bb* —— 同渲染器多 pending 并发不串窗口)。 */
    private void startViews(PendingBake pb) {
        pb.res = bakeRes(pb.st.bbSize);
        pb.tex = allocBbTex(pb.need);
        pb.bakedMask = 0;
        pb.viewsDone = 0;
        pb.half = pb.st.bbSize * 0.5f;
        pb.cx = pb.st.bbCX;
        pb.cy = pb.st.bbCY;
        pb.stage = 2;   // 0=补齐即时套缺视角, 1=测量, 2=烘新套视角
    }

    /** 烘一个视角。返回 true = 全部视角完成 (已原子替换旧套)。 */
    private boolean stepViews(PendingBake pb) throws Exception {
        int idx = pickNextView(pb);
        if (idx < 0) { finishPending(pb); return true; }
        bakeOnce(pb.st, pb.entity, pb.renderer, pb.half, pb.cx, pb.cy, 0f,
                viewDegOf(idx, pb.need, pb.vertical), viewElevOf(idx, pb.need, pb.vertical),
                pb.animate, pb.partial, pb.tex[idx], pb.skin, null, pb.res, null, null);
        pb.bakedMask |= 1L << idx;
        pb.viewsDone++;
        if (pb.viewsDone >= pb.need) { finishPending(pb); return true; }
        return false;
    }

    /** 下一个要烘的视角: 玩家正在看的 (wantedView) 优先, 其余按环形顺序补齐。 */
    private int pickNextView(PendingBake pb) {
        BakedSet live = pb.st.bbSets.get(pb.key);   // 即时套/旧套: 玩家当前需要的视角
        int want = live != null ? live.wantedView : -1;
        if (want >= 0 && want < pb.need && (pb.bakedMask & (1L << want)) == 0) return want;
        for (int i = 0; i < pb.need; i++) if ((pb.bakedMask & (1L << i)) == 0) return i;
        return -1;
    }

    private void finishPending(PendingBake pb) throws Exception {
        BakedSet ns = new BakedSet(pb.skin, pb.key, pb.tex, 0, pb.vertical, pb.res, pb.half, pb.half, pb.cx, pb.cy, 0f);
        ns.bakedMask = pb.bakedMask;   // 必须带走已烘位图: 丢掉它 hasView 恒 false -> nearestBaked 恒 0 = 精测完成后永远只画第 0 面
        ns.wantedView = -1;
        ns.translucent = scanTranslucent(pb.tex[0], pb.res);
        ns.nextRefreshMs = System.currentTimeMillis() + refreshIntervalMs();   // 首烘后隔一个间隔再开始动态刷新
        putBakedSet(pb.st, ns);
        log("DEBUG", "billboard baked " + pb.renderer.getClass().getSimpleName() + " [" + pb.skin + "]: " + pb.need
                + " 视角, quad " + String.format("%.1f", pb.st.bbSize) + "m, 中心 ("
                + String.format("%.1f", pb.cx) + "," + String.format("%.1f", pb.cy) + ",0.0) [异步精测]");
    }

    /** 理想视角下标 (drawBillboard 绘制与 bakeInstant 首烘共用; flatKind>0 固定 0)。 */
    private int idealViewIndex(int need, boolean vertical, Object entity, Object player) throws Exception {
        int nh = vertical ? need - 2 : need;
        float pyaw = player != null ? F_ROTYAW.getFloat(player) : 0f;
        float eyaw = F_RENDERYAW.getFloat(entity);
        float step = 360f / nh;
        if (vertical && player != null) {
            // 顶/底视图按「相机->实体方向」的俯仰角选择, 而非玩家自身俯仰:
            // 与寄生虫同高度低头看时, 实体方向仍接近水平, 应显示侧视图 (玩家俯仰会误切顶视图)
            double ddx = posXF.getDouble(entity) - posXF.getDouble(player);
            double ddy = posYF.getDouble(entity) - posYF.getDouble(player);
            double ddz = posZF.getDouble(entity) - posZF.getDouble(player);
            float pitchTo = (float) (-Math.toDegrees(Math.atan2(ddy, Math.sqrt(ddx * ddx + ddz * ddz))));   // MC 约定: 正=低头
            if (pitchTo > 75f) return nh;            // 实体在相机下方 -> 顶视图 (从上方采样)
            if (pitchTo < -75f) return nh + 1;       // 实体在相机上方 -> 底视图 (从下方采样)
        }
        return Math.round((pyaw - eyaw) / step) & (nh - 1);   // nh 是 2 的幂
    }

    /** 显存上限: 超过 billboardVramMb 时淘汰最久未画的套装 (至少 60s 没画过)。
     *  即时首烘让被淘汰套装的重建成本降到 1 次烘焙, 淘汰不再昂贵。 */
    private void maybeEvictVram() {
        if (clientFrame - lastEvictFrame < 300) return;   // ~15s 检查一次
        lastEvictFrame = clientFrame;
        long cap = billboardVramMb * 1024L * 1024L;
        long total = 0;
        for (RState st : states.values()) for (BakedSet s : st.bbSets.values()) total += s.vramBytes;
        for (RState cst : compStates.values()) for (BakedSet s : cst.bbSets.values()) total += s.vramBytes;
        if (total <= cap) return;
        int evicted = 0;
        long freed = 0;
        while (total > cap) {
            RState bestSt = null;
            BakedSet best = null;
            long bestMs = Long.MAX_VALUE;
            long now = System.currentTimeMillis();
            for (RState st : states.values()) {
                for (BakedSet s : st.bbSets.values()) {
                    if (now - s.lastDrawMs < 60000) continue;   // 60s 内画过: 活跃, 不淘 (墙钟, 帧率无关)
                    if (s.lastDrawMs < bestMs) { bestMs = s.lastDrawMs; best = s; bestSt = st; }
                }
            }
            if (best == null) break;   // 剩余全是活跃套: 宁可超限也不闪断
            total -= best.vramBytes;
            freed += best.vramBytes;
            evicted++;
            deleteBbTex(best.tex);
            bestSt.bbSets.remove(best.cacheKey);
        }
        if (evicted > 0) log("DEBUG", "billboard vram cap " + billboardVramMb + "MB: evicted " + evicted
                + " sets, freed " + (freed >> 20) + "MB (即时首烘可低成本重建)");
    }

    /** 纯色档 (q1/q2): 不烘视角贴图。q1 = 碰撞箱矩形 + 皮肤均色 (1x1 纹理, 零 FBO);
     *  q2 = 4 视角并集剪影 (128x128, RGB=皮肤均色, A=轮廓), 与观察方向无关。 */
    private void bakeFlatSet(Object entity, Object renderer, RState st, ResourceLocation skin, long key, int prevTex) throws Exception {
        float[] avg = skinAverageColor(skin);
        if (avg == null) { avg = new float[]{1f, 1f, 1f}; log("WARN", "skin avg color unreadable, fallback white: " + skin); }
        BakedSet ns;
        if (billboardQuality == 1) {
            float ew = F_WIDTH.getFloat(entity), eh = F_HEIGHT.getFloat(entity);
            float qw = Math.max(ew, eh) * 0.6f, qh = eh * 0.6f + 0.1f;
            int tex = GL11.glGenTextures();
            gst(G_BINDTEX, tex);   // 走 GST 保持绑定缓存同步
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_CLAMP);
            ByteBuffer px = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder());
            px.put(0, (byte) (avg[0] * 255f));
            px.put(1, (byte) (avg[1] * 255f));
            px.put(2, (byte) (avg[2] * 255f));
            px.put(3, (byte) 255);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, 1, 1, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, px);
            ns = new BakedSet(skin, key, new int[]{tex}, 1, false, 128, qw, qh, 0f, eh * 0.5f, 0f);
        } else {
            float half = st.bbSize * 0.5f;
            int res = bakeRes(st.bbSize);
            ByteBuffer mask = ByteBuffer.allocateDirect(res * res).order(ByteOrder.nativeOrder());
            ByteBuffer buf = ByteBuffer.allocateDirect(res * res * 4).order(ByteOrder.nativeOrder());
            if (!beginFboSession()) { st.bbFailed = true; gst(G_BINDTEX, prevTex); return; }
            try {
                for (int attempt = 0; attempt < 2; attempt++) {
                    for (int p = 0; p < res * res; p++) mask.put(p, (byte) 0);
                    boolean edge = false;
                    for (int v = 0; v < 4; v++) {
                        bakeOnce(st, entity, renderer, half, st.bbCX, st.bbCY, st.bbCZ, v * 90f, 0f, false, 0f, -1, skin, buf, res, null, null);
                        for (int y = 0; y < res; y++) {
                            for (int x = 0; x < res; x++) {
                                int a = buf.get((y * res + x) * 4 + 3) & 0xFF;
                                if (a <= 16) continue;
                                if (x <= 1 || x >= res - 2 || y <= 1 || y >= res - 2) edge = true;
                                int p = y * res + x;
                                if (a > (mask.get(p) & 0xFF)) mask.put(p, (byte) a);
                            }
                        }
                    }
                    if (edge && attempt == 0) { half *= 1.6f; continue; }   // 剪影贴边 = 侧视轮廓超出窗口, 加大重测
                    break;
                }
            } finally {
                endFboSession();
            }
            ByteBuffer px = ByteBuffer.allocateDirect(res * res * 4).order(ByteOrder.nativeOrder());
            int r = (int) (avg[0] * 255f), g = (int) (avg[1] * 255f), b = (int) (avg[2] * 255f);
            for (int p = 0; p < res * res; p++) {
                px.put(p * 4, (byte) r);
                px.put(p * 4 + 1, (byte) g);
                px.put(p * 4 + 2, (byte) b);
                px.put(p * 4 + 3, mask.get(p));
            }
            int tex = GL11.glGenTextures();
            gst(G_BINDTEX, tex);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_CLAMP);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, res, res, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, px);
            ns = new BakedSet(skin, key, new int[]{tex}, 2, false, res, half, half, st.bbCX, st.bbCY, st.bbCZ);
        }
        BakedSet old = st.bbSets.put(key, ns);
        deleteBbTex(old == null ? null : old.tex);
        gst(G_BINDTEX, prevTex);
        log("DEBUG", "billboard flat baked " + renderer.getClass().getSimpleName() + " [" + skin + "]: "
                + (billboardQuality == 1 ? "纯色块" : "纯色剪影") + ", 色 ("
                + Math.round(avg[0] * 255) + "," + Math.round(avg[1] * 255) + "," + Math.round(avg[2] * 255) + ")");
    }

    /** 读皮肤贴图求均色 (一次 glGetTexImage, 无 FBO 渲染): 非透明像素 RGB 均值。 */
    private float[] skinAverageColor(ResourceLocation skin) throws Exception {
        gst(G_SETACTIVETEX, GL13.GL_TEXTURE0);
        int prev = glGetInt(GL11.GL_TEXTURE_BINDING_2D);
        try {
            callBindTexture(skin);   // 实体正在渲染, 皮肤必已加载
            int w = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
            int h = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
            if (w <= 0 || h <= 0 || w * h > 1024 * 1024) return null;
            ByteBuffer buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
            long r = 0, g = 0, b = 0;
            int cnt = 0;
            for (int i = 0; i < w * h; i++) {
                if ((buf.get(i * 4 + 3) & 0xFF) > 16) {
                    r += buf.get(i * 4) & 0xFF;
                    g += buf.get(i * 4 + 1) & 0xFF;
                    b += buf.get(i * 4 + 2) & 0xFF;
                    cnt++;
                }
            }
            if (cnt == 0) return new float[]{1f, 1f, 1f};
            return new float[]{(float) ((double) r / cnt) / 255f, (float) ((double) g / cnt) / 255f, (float) ((double) b / cnt) / 255f};
        } finally {
            gst(G_BINDTEX, prev);
        }
    }

    /** 删除 billboard 纹理 (先把 GST 绑定缓存从可能被删的 id 上解绑 —— GL 会复用删除的 id)。 */
    private void deleteBbTex(int[] tex) {
        if (tex == null) return;
        gst(G_SETACTIVETEX, GL13.GL_TEXTURE0);
        gst(G_BINDTEX, 0);
        for (int t : tex) GL11.glDeleteTextures(t);
    }

    /** 扫描 sprite 的 alpha 分布: 含中间 alpha (半透明身体/史莱姆等) 才在绘制时开混合。
     *  不透明 sprite 强制关混合 —— 无论 GL 状态怎么被残留污染, 不透明生物都不可能被画成半透明。 */
    private boolean scanTranslucent(int tex, int res) throws Exception {
        gst(G_SETACTIVETEX, GL13.GL_TEXTURE0);
        int prev = glGetInt(GL11.GL_TEXTURE_BINDING_2D);
        try {
            gst(G_BINDTEX, tex);
            ByteBuffer buf = ByteBuffer.allocateDirect(res * res * 4).order(ByteOrder.nativeOrder());
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
            for (int i = 3; i < buf.capacity(); i += 4) {   // 逐像素 alpha (RGBA)
                int a = buf.get(i) & 0xFF;
                if (a > 0 && a < 250) return true;
            }
            return false;
        } finally {
            gst(G_BINDTEX, prev);
        }
    }

    /** 动态档刷新: 按皮肤独立计时, 到点入队下一视角 (轮转), 帧末全局一次 FBO 会话统一处理
     *  (摊平 FBO 切换开销)。时间基准天然去重「同帧多实体同皮肤」: 首个实体入队后
     *  nextRefreshMs 前移一个间隔, 同帧其余实体全部跳过。 */
    /** interval 由调用方决定: 伴随实体用限频版 (花蕊是静态装饰, 摆动周期 0.5-3s, 250ms 采样足够,
     *  省掉 q9/q10 每 50ms 一次的大模型 FBO 渲染 —— 那相当于每秒多烘 20 次花蕊模型)。
     *  onlyKey: 只刷新当前实体自己的变体 (刷新用当前实体渲染, 装备不同的变体不能拿别的实体刷)。 */
    private void refreshIfNeeded(Object entity, Object renderer, RState st, float partial, long onlyKey, long interval) throws Exception {
        if (interval <= 0) return;   // 静态档 (q0-q4) 不刷新
        long eff = Math.max(interval, frameActiveSets * 20L);   // 同屏活跃皮肤越多, 刷新间隔越长 (FBO 预算均摊)
        long now = System.currentTimeMillis();
        for (BakedSet s : st.bbSets.values()) {
            if (s.cacheKey != onlyKey) continue;   // 别的装备变体: 不能用当前实体刷 (装备不同)
            if (s.provisional) continue;   // 即时套: 窗口与 st.bb* 不一致, 刷新会串窗口; 由 PendingBake 完成整套替换
            if (!recentlyDrawn(s)) continue;
            if (now < s.nextRefreshMs) continue;
            int n = s.tex.length;
            if (n <= 0) continue;
            int p = s.rrCursor++ % n;   // vertical 档 n 不是 2 的幂, 用取模
            bbQueue.add(new Object[]{st, renderer, entity, s.skin, s, p, partial,
                    st.modelSwaps ? freshBakeModel(st, renderer) : null});   // Pre 时捕获 (帧末 mainModel 可能已被换走)
            s.nextRefreshMs = now + eff;
        }
    }

    private boolean recentlyDrawn(BakedSet s) {
        return s.lastDrawFrame >= clientFrame - 120;   // ~2 秒内画过才值得刷新
    }

    /** sprite 缓存键 = 皮肤 hash + 装备指纹。盔甲/手持物是 per-entity 的 (冰雪守卫每只随机穿
     *  4 种装备之一, LayerBipedArmor 渲染的就是装备), per-renderer 共享一套会把第一只的装备
     *  顶给全部同类 -> 按装备分变体。无装备 = 0 (怨灵半透明身体这类 per-renderer 层共享)。 */
    private static long cacheKey(ResourceLocation skin, long eq) {
        return ((long) skin.hashCode()) << 32 | (eq & 0xFFFFFFFFL);
    }

    /** 实体装备指纹 (主手/副手/四甲的 item 哈希)。非 Living 或解析失败 = 0。 */
    private long eqKey(Object entity) {
        if (M_GETITEM == null || M_ARMORLIST == null || M_GETMAINHAND == null || M_GETOFFHAND == null) return 0L;
        if (!(entity instanceof net.minecraft.entity.EntityLivingBase)) return 0L;
        try {
            int h = 0;
            h = h * 1000003 + itemHash(M_GETMAINHAND.invoke(entity));
            h = h * 1000003 + itemHash(M_GETOFFHAND.invoke(entity));
            Iterable<?> armor = (Iterable<?>) M_ARMORLIST.invoke(entity);
            if (armor != null) for (Object st : armor) h = h * 1000003 + itemHash(st);
            return (long) h & 0xFFFFFFFFL;
        } catch (Throwable t) {
            return 0L;
        }
    }

    private int itemHash(Object stack) {
        if (stack == null) return 0;
        try {
            Object item = M_GETITEM.invoke(stack);
            return item == null ? 0 : System.identityHashCode(item);   // Item 是单例, 会话内稳定
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 空/坏测量的兜底: 沿用该渲染器上次成功的测量窗口 (几何按渲染器共享, 窗口稳定)。
     *  用于 P 键重置/瞬态后的重测失败 —— 旧窗口略陈旧好过没有 billboard (闪烁/消失)。 */
    private boolean useLastGood(RState st, Object renderer, ResourceLocation skin, String why) {
        if (st.lgSize <= 0) return false;
        if (st.bbEmptyLogged.add(skin))
            log("INFO", "billboard: " + why + ", reuse last good window " + String.format("%.1f", st.lgSize) + "m: "
                    + renderer.getClass().getSimpleName());
        st.bbCX = st.lgCX;
        st.bbCY = st.lgCY;
        st.bbCZ = 0f;
        st.bbSize = st.lgSize;
        st.bbFailed = false;
        return true;
    }

    private static final float[] REST_POSE = {0f, 0f, 0f, 0f};   // 静息姿态 [limbSwing, limbSwingAmount, netHeadYaw, headPitch]

    /** 读回缓冲的 alpha 包围盒 (alpha>16), 写入 out = {minX, maxX, minY, maxY}。 */
    private static void scanAlpha(ByteBuffer buf, int res, int[] out) {
        for (int y = 0; y < res; y++) {
            for (int x = 0; x < res; x++) {
                if ((buf.get((y * res + x) * 4 + 3) & 0xFF) > 4) {   // 4: 含怨灵半透明身体 (alpha 0.15) 等淡像素
                    if (x < out[0]) out[0] = x;
                    if (x > out[1]) out[1] = x;
                    if (y < out[2]) out[2] = y;
                    if (y > out[3]) out[3] = y;
                }
            }
        }
    }

    /** 空测量失败: 退避冷却 (40->80->160->320->600 帧)。冷却期 handleBillboard 不取消 Pre = 原版 3D 兜底。 */
    private void bbEmptyFail(RState st, Object renderer, ResourceLocation skin) {
        if (st.bbEmptyLogged.add(skin)) {
            log("INFO", "billboard: model renders empty (culled/transient state), vanilla fallback + retry: "
                    + renderer.getClass().getSimpleName());
        }
        st.bbEmptyStreak = Math.min(st.bbEmptyStreak + 1, 8);
        st.bbFailed = true;
        st.bbRetryFrame = clientFrame + Math.min(40 << Math.min(st.bbEmptyStreak - 1, 4), 600);
    }

    /** 剪影测量: 大窗口渲染模型, 读回 alpha 求包围盒 -> quad 尺寸/中心。
     *  三方向 (正视/侧视/顶视) 取最大投影: 只测正视时, 模型深度 (侧视宽度/顶视高度) 会超出
     *  窗口被裁掉 (q6+ 顶/底视图与侧面视角尤其明显); 边距 1.25 给动画摆动留余量。
     *  初始窗口 = 4x 实体尺寸 + 8: 部件可能远超碰撞箱 (调度柱花蕊在柱顶 +3m, 古系触手展开),
     *  窗口太小且未贴边时剪影会静默漏掉外侧部件 (表现为「侧面看不到花蕊」)。
     *  动态档 (q7+) 用 3 个动画相位取并集: 触须/毛发按 ageInTicks 正弦摆动, 单相位测量会
     *  被某个摆幅峰值超出窗口 -> 烘焙裁掉肢体 (表现为「概率显示成奇怪平面图像」)。
     *  另外合成 3 个头部姿态 (±75° 偏航 / ±35° 俯仰) + 全步幅 (la=1): 头/颈在长脖子上,
     *  单一头部姿态测的窗口会被后续转头超出 (踏虚兽「部分身体在相机之外」)。
     *  空剪影不再永久隐藏: 走 bbFailed + 退避冷却重试 (40->80->160->320->600 帧; 瞬态空测量,
     *  如 mode 切换瞬间/实体刚生成渲染状态未就绪, 下次重试即可恢复); 冷却期 handleBillboard
     *  不取消 Pre = 原版 3D 兜底 (mode 6 下原版也是被剔除的隐形, 视觉一致)。
     *  剪影小于碰撞箱 = 测量瞬间模型大部分不可见, 回退碰撞箱窗口
     *  (否则烘焙把整模型塞进小窗口会放大成碎片 = 「十分奇怪的平面图像」)。 */
    private void measureSilhouette(Object entity, Object renderer, RState st, ResourceLocation skin) throws Exception {
        float ew = F_WIDTH.getFloat(entity), eh = F_HEIGHT.getFloat(entity);
        float w = Math.max(ew, eh) * 4f + 8f;
        boolean dyn = refreshIntervalMs() > 0;   // 动态档: 多相位采样覆盖动画摆幅
        int phases = 3;   // 3 个 age 相位 x 3 个头部姿态, 全档统一 (静态档 sprite 永不重烘, 更需要包住动画包络)
        if (!beginFboSession()) { st.bbFailed = true; return; }
        try {
            for (int attempt = 0; attempt < 4; attempt++) {
                ByteBuffer buf = ByteBuffer.allocateDirect(BB_RES * BB_RES * 4).order(ByteOrder.nativeOrder());
                float cx = 0f, cy = 0f, maxExt = 0f;
                boolean edge = false;
                for (int v = 0; v < 3; v++) {
                    float vd = v == 1 ? 90f : 0f;           // 侧视: 投影 = (深度, 高度)
                    float ve = v == 2 ? 90f : 0f;           // 顶视: 投影 = (宽度, 深度)
                    // v0 以原点为中心测出包围盒中心 (cx,cy); v1/v2 以 (cx,cy,0) 为窗口中心,
                    // 与 bakeSet 的 translate(-cx,-cy,-cz) 取景一致, 半径按窗口中心算
                    int[] mm = {BB_RES, -1, BB_RES, -1};   // {minX, maxX, minY, maxY}
                    if (v == 0) {
                        // 廉价预检 (静息姿态, 1 次烘焙): 模型完全不可见 (瞬态/被剔除/半透明 alpha 过低)
                        // 时 1 次就失败, 不再跑满 27 次 FBO 烘焙 —— 空测量重试循环是掉帧源
                        bakeOnce(st, entity, renderer, w * 0.5f, 0f, 0f, 0f, 0f, 0f, dyn, 0f, -1, skin, buf, BB_RES, 0f, REST_POSE);
                        scanAlpha(buf, BB_RES, mm);
                        if (mm[1] < 0) {
                            if (useLastGood(st, renderer, skin, "empty measure")) return;   // 沿用末次好窗口
                            bbEmptyFail(st, renderer, skin);
                            return;
                        }
                    }
                    for (int p = 0; p < phases; p++) {
                        for (int h = 0; h < 3; h++) {
                            // 合成极端姿态: 全步幅 (la=1) + 头部左右扫掠 (±75°) + 俯仰 (±35°) ——
                            // 头/颈在长脖子上, 单一头部姿态测的窗口会被后续转头超出 (踏虚兽「部分身体在相机之外」)
                            float[] poseOv = {0f, 1f, 75f * (h == 1 ? 1f : h == 2 ? -1f : 0f), 35f * (h == 1 ? 1f : h == 2 ? -1f : 0f)};
                            Float ageShift = (float) (p * 4);   // 相位采样: 覆盖 ~12tick 的快速摆动周期
                            bakeOnce(st, entity, renderer, w * 0.5f, v == 0 ? 0f : cx, v == 0 ? 0f : cy, 0f, vd, ve, dyn, 0f, -1, skin, buf, BB_RES, ageShift, poseOv);
                            scanAlpha(buf, BB_RES, mm);
                        }
                    }
                    if (mm[1] < 0) {
                        // 模型全隐 (mode 6 / 瞬态不可见) -> 退避冷却后重试, 期间原版 3D 兜底
                        if (!useLastGood(st, renderer, skin, "empty measure")) bbEmptyFail(st, renderer, skin);
                        return;
                    }
                    if (mm[0] <= 1 || mm[1] >= BB_RES - 2 || mm[2] <= 1 || mm[3] >= BB_RES - 2) {
                        edge = true;   // 剪影贴边 = 溢出窗口, 加倍重测
                        break;
                    }
                    float px = w / BB_RES;
                    if (v == 0) {
                        cx = (mm[0] + mm[1]) * 0.5f * px - w * 0.5f;
                        cy = (mm[2] + mm[3]) * 0.5f * px - w * 0.5f;
                        maxExt = Math.max(mm[1] - mm[0], mm[3] - mm[2]) * 0.5f * px;
                    } else {
                        // 相对窗口中心的最大半径 (深度轴由此覆盖)
                        maxExt = Math.max(maxExt, Math.max(Math.abs(mm[0] - BB_RES * 0.5f), Math.abs(mm[1] - BB_RES * 0.5f)) * px);
                        maxExt = Math.max(maxExt, Math.max(Math.abs(mm[2] - BB_RES * 0.5f), Math.abs(mm[3] - BB_RES * 0.5f)) * px);
                    }
                }
                if (edge) { w *= 2f; continue; }
                float size = maxExt * 2f * 1.25f + 0.05f;
                float floor = Math.max(ew, eh) * 1.05f;
                if (size < floor) {
                    // 剪影可疑地小于碰撞箱 (测量瞬间大部分不可见): 回退碰撞箱窗口, 防烘焙放大成碎片
                    if (st.bbEmptyLogged.add(skin)) {
                        log("INFO", "billboard: silhouette " + String.format("%.1f", size) + "m < hitbox, fallback window: "
                                + renderer.getClass().getSimpleName());
                    }
                    st.bbCX = 0f;
                    st.bbCY = eh * 0.5f;   // 碰撞箱中心 (blocks, 相对实体坐标; 框架中心=设计点 (-cx, 1.501-cy))
                    st.bbCZ = 0f;
                    st.bbSize = Math.max(ew, eh) * 1.3f;
                } else {
                    // 合理性守卫: 模型应站在实体原点上方 (脚在 y≈0)。共享模型残留的上一只实体状态
                    // (isChild/姿态) 可能测出跑到窗口外的包围盒 (实测 center -3.4m), 烘出去就是
                    // 「小号/悬空」的 sprite —— 拒绝本次测量, 退避后重试
                    float lim = Math.max(ew, eh);
                    if (cy < -1.5f || cy > eh * 2.5f + 2f || Math.abs(cx) > lim + 1f) {
                        if (st.bbEmptyLogged.add(skin)) {
                            log("INFO", "billboard: implausible silhouette center (transient model state), retry: "
                                    + renderer.getClass().getSimpleName());
                        }
                        st.bbEmptyStreak = Math.min(st.bbEmptyStreak + 1, 8);
                        if (useLastGood(st, renderer, skin, "implausible silhouette center")) return;   // 沿用末次好窗口
                        st.bbFailed = true;
                        st.bbRetryFrame = clientFrame + Math.min(40 << Math.min(st.bbEmptyStreak - 1, 4), 600);
                        return;
                    }
                    st.bbCX = cx;
                    st.bbCY = cy;
                    st.bbCZ = 0f;
                    st.bbSize = size;
                }
                st.lgSize = st.bbSize;   // 记录末次成功窗口 (重测失败时的兜底)
                st.lgCX = st.bbCX;
                st.lgCY = st.bbCY;
                st.bbEmptyStreak = 0;   // 测量成功, 重置退避
                st.bbEmptyLogged.remove(skin);   // 测量成功, 重置空剪影日志限频
                return;
            }
            log("WARN", "billboard silhouette overflow: " + renderer.getClass().getSimpleName()
                    + " (窗口加倍 4 次仍贴边, 模型远超碰撞箱)");
            st.bbFailed = true;
            st.bbRetryFrame = clientFrame + 600;   // 真溢出: 30s 长冷却 (重测代价高)
        } finally {
            endFboSession();
        }
    }

    /** 诊断: 记录两个纹理单元的绑定/启用/纹理矩阵 (raw glActiveTexture 临时切换, 结束恢复真实单元)。 */
    private void logTexState(Object renderer, String tag) {
        try {
            int saved = glGetInt(GL13.GL_ACTIVE_TEXTURE);
            int b0 = glGetInt(GL11.GL_TEXTURE_BINDING_2D);
            boolean e0 = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
            TM_BUF.clear(); GL11.glGetFloat(GL11.GL_TEXTURE_MATRIX, TM_BUF);
            float m0 = TM_BUF.get(0), m12 = TM_BUF.get(12), m13 = TM_BUF.get(13);
            GL13.glActiveTexture(GL13.GL_TEXTURE1);
            int b1 = glGetInt(GL11.GL_TEXTURE_BINDING_2D);
            boolean e1 = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
            TM_BUF.clear(); GL11.glGetFloat(GL11.GL_TEXTURE_MATRIX, TM_BUF);
            float n0 = TM_BUF.get(0), n12 = TM_BUF.get(12), n13 = TM_BUF.get(13);
            GL13.glActiveTexture(saved);
            log("INFO", "tex[" + tag + "] " + renderer.getClass().getSimpleName()
                    + " active=" + (saved - GL13.GL_TEXTURE0)
                    + " u0=" + b0 + (e0 ? "/on" : "/off") + " tm=" + m0 + "," + m12 + "," + m13
                    + " | u1=" + b1 + (e1 ? "/on" : "/off") + " tm=" + n0 + "," + n12 + "," + n13);
        } catch (Throwable t) {
            log("WARN", "texstate failed: " + t);
        }
    }

    /** 诊断: 把当前绑定的纹理内容写成 PNG (logs/tex_*.png)。 */
    private void dumpBoundTexture(Object renderer, int texId) {
        try {
            if (bakeDumpDir == null || texId <= 0) return;
            gst(G_SETACTIVETEX, GL13.GL_TEXTURE0);
            gst(G_BINDTEX, texId);
            int w = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
            int h = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
            if (w <= 0 || h <= 0 || w * h > 2048 * 2048) return;
            ByteBuffer buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder());
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int i = (y * w + x) * 4;
                    img.setRGB(x, h - 1 - y, ((buf.get(i + 3) & 0xFF) << 24) | ((buf.get(i) & 0xFF) << 16)
                            | ((buf.get(i + 1) & 0xFF) << 8) | (buf.get(i + 2) & 0xFF));
                }
            }
            javax.imageio.ImageIO.write(img, "png", new File(bakeDumpDir, "tex_" + renderer.getClass().getSimpleName() + "_" + texId + ".png"));
        } catch (Throwable t) {
            log("WARN", "tex dump failed: " + t);
        }
    }

    /** 诊断: 把当前 FBO 内容写成 PNG (logs/bake_*.png), 首烘时触发。 */
    private void dumpBake(Object renderer, ResourceLocation skin, float viewDeg, int res) {
        try {
            if (bakeDumpDir == null) return;
            ByteBuffer buf = ByteBuffer.allocateDirect(res * res * 4).order(ByteOrder.nativeOrder());
            GL11.glReadPixels(0, 0, res, res, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buf);
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(res, res, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < res; y++) {
                for (int x = 0; x < res; x++) {
                    int i = (y * res + x) * 4;
                    int a = buf.get(i + 3) & 0xFF, r = buf.get(i) & 0xFF, g = buf.get(i + 1) & 0xFF, b = buf.get(i + 2) & 0xFF;
                    img.setRGB(x, res - 1 - y, (a << 24) | (r << 16) | (g << 8) | b);
                }
            }
            String p = skin.toString();
            p = p.substring(p.lastIndexOf('/') + 1);
            javax.imageio.ImageIO.write(img, "png", new File(bakeDumpDir,
                    "bake_" + renderer.getClass().getSimpleName() + "_" + p + "_v" + Math.round(viewDeg) + ".png"));
        } catch (Throwable t) {
            log("WARN", "bake dump failed: " + t);
        }
    }

    /** 开始一次 FBO 会话: 保存状态 + 绑定全局 FBO + 设视口。会话内可连续多次 bakeOnce (共享 FBO 绑定/视口)。
     *  返回 false = FBO 创建失败 (调用方应放弃烘焙)。 */
    private boolean beginFboSession() {
        if (sesActive) return true;
        gst(G_SETACTIVETEX, GL13.GL_TEXTURE0);   // 烘焙必须发生在单元 0 (调用点可能在原版/其他层留下的单元 1 状态里)
        sesPrevFbo = glGetInt(GL30.GL_FRAMEBUFFER_BINDING);
        sesPrevMatrixMode = glGetInt(GL11.GL_MATRIX_MODE);
        VP_BUF.clear();   // 注意: allocateDirect(N) 是 N 字节, asIntBuffer 后只剩 N/4 元素 -> 必须 64 字节才有 16 元素
        GL11.glGetInteger(GL11.GL_VIEWPORT, VP_BUF);
        sesVp = new int[]{VP_BUF.get(0), VP_BUF.get(1), VP_BUF.get(2), VP_BUF.get(3)};
        sesWasBlend = GL11.glIsEnabled(GL11.GL_BLEND);
        sesWasCull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        sesWasFog = GL11.glIsEnabled(GL11.GL_FOG);
        CC_BUF.clear();
        GL11.glGetFloat(GL11.GL_COLOR_CLEAR_VALUE, CC_BUF);
        ensureGlobalFbo();
        if (gFbo == 0) return false;
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, gFbo);
        gst(G_CLEARCOLOR, 0f, 0f, 0f, 0f);   // 视口由 bakeOnce 按 set 分辨率设置
        sesActive = true;
        return true;
    }

    private void endFboSession() {
        if (!sesActive) return;
        GL11.glMatrixMode(sesPrevMatrixMode);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, sesPrevFbo);
        GL11.glViewport(sesVp[0], sesVp[1], sesVp[2], sesVp[3]);
        if (sesWasCull) gst(G_ENABLECULL);
        if (sesWasBlend) gst(G_ENABLEBLEND);
        if (sesWasFog) gst(G_ENABLEFOG);
        gst(G_CLEARCOLOR, CC_BUF.get(0), CC_BUF.get(1), CC_BUF.get(2), CC_BUF.get(3));
        sesActive = false;
    }

    /** 全局共享 FBO (所有渲染器共用, 只建一次)。 */
    private void ensureGlobalFbo() {
        if (gFbo != 0) return;
        gFbo = GL30.glGenFramebuffers();
        gRbo = GL30.glGenRenderbuffers();
        gColorTex = GL11.glGenTextures();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, gFbo);
        gst(G_BINDTEX, gColorTex);   // 走 GST 保持绑定缓存同步
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, 32856, BB_RES_MAX, BB_RES_MAX, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);   // 32856=RGBA8, 与原版 Framebuffer 相同; FBO 开到最大, 烘焙按 set 分辨率用视口划区
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0, GL11.GL_TEXTURE_2D, gColorTex, 0);
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, gRbo);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, 33190, BB_RES_MAX, BB_RES_MAX);   // 0x81A6 GL_DEPTH_COMPONENT24 (与原版 Framebuffer 相同)
        GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT, GL30.GL_RENDERBUFFER, gRbo);
        if (GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) != GL30.GL_FRAMEBUFFER_COMPLETE) {
            log("ERROR", "billboard framebuffer incomplete");
            gFbo = 0;
        }
    }

    /** 会话内烘一帧: 清屏 + 摆姿 + 复刻 prepareScale 渲染 + 拷贝到 copyToTex (readback!=null 时读回像素)。
     *  elevDeg: 俯仰采样角 (0=水平, +90=顶视图, -90=底视图); res: 本次烘焙分辨率 (自适应);
     *  ageShift: 动画相位偏移 (tick), null=用实体当前 age (剪影多相位测量用);
     *  poseOv: 合成姿态 [limbSwing, limbSwingAmount, netHeadYaw, headPitch], null=按 animate 从实体取。 */
    private void bakeOnce(RState st, Object entity, Object renderer, float half, float cx, float cy, float cz,
                          float viewDeg, float elevDeg, boolean animate, float partial, int copyToTex, ResourceLocation skin,
                          ByteBuffer readback, int res, Float ageShift, float[] poseOv) throws Exception {
        GL11.glViewport(0, 0, res, res);   // 每次烘焙按 set 分辨率设视口 (FBO 本体是 BB_RES_MAX)
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        int prevMatMode = glGetInt(GL11.GL_MATRIX_MODE);
        boolean isLiving = entity instanceof net.minecraft.entity.EntityLivingBase;   // 伴随实体 EntityBodyModel extends Entity (非 Living)
        Object onlyModel = skinSwitchModel(st, entity);   // 多静态模型渲染器 (触手/生物质): 只烘该皮肤对应的模型
        float ls = 0f, la = 0f, hy = 0f, hp = 0f;
        // setRotationAngles 的 ageInTicks 必须与原版一致 = renderer.handleRotationFloat(entity, partial):
        // RenderParrot 重写为 getCustomBob (sin(flap)*flapSpeed 小幅振荡), ModelParrot 的
        // STANDING/FLYING 分支用它做 rotationPointY += age*0.3 的悬浮起伏 —— 传原始 ticksExisted
        // 会让模型每 tick 下沉 0.3 模型单位 (60s = -22m), 飞起的鹦鹉重测中心 -1.3/-3.4m 直至
        // 空剪影 = 「鹦鹉飞起来就消失」。其余渲染器默认实现返回 ticksExisted+partial, 行为不变。
        float age = F_TICKS.getInt(entity) + partial + (ageShift != null ? ageShift : 0f);
        if (M_HANDLEROT != null && isLiving) {
            try {
                Object r = invokeR(renderer, M_HANDLEROT, entity, partial);
                if (r instanceof Float) {
                    float bob = (Float) r;
                    if (!Float.isNaN(bob) && !Float.isInfinite(bob)) age = bob + (ageShift != null ? ageShift : 0f);
                }
            } catch (Throwable ignored) {}
        }
        if (poseOv != null) { ls = poseOv[0]; la = poseOv[1]; hy = poseOv[2]; hp = poseOv[3]; }
        else if (animate) {
            if (isLiving) {
                ls = F_LIMBSWING.getFloat(entity);
                la = F_LIMBAMT.getFloat(entity);
                hy = F_HEADYAW.getFloat(entity) - F_RENDERYAW.getFloat(entity);
                hp = F_PITCH.getFloat(entity);
            } else if (F_BM_LIMBSWING != null) {
                ls = F_BM_LIMBSWING.getFloat(entity);   // EntityBodyModel 自带字段 (每 tick 拷贝父实体)
                la = F_BM_LIMBAMT.getFloat(entity);
                hy = F_BM_HEADYAW.getFloat(entity) - F_BM_RENDERYAW.getFloat(entity);
            }
        }
        java.util.List<Object[]> bakeModels = bakeModelOverride != null
                ? java.util.Collections.singletonList(new Object[]{bakeModelOverride, renderer}) : st.allModels;
        for (Object[] mr : bakeModels) {
            if (onlyModel != null && mr[0] != onlyModel) continue;   // 多静态模型渲染器只动画该皮肤对应的模型
            // 共享模型的 isChild/isRiding/swingProgress 由 RenderLivingBase.doRender 在 Pre 事件之后
            // 按「当前实体」写入 —— 测量/烘焙时残留的是上一只实体的值: 首烘碰上幼崽会把整个渲染器
            // 的 sprite 烘成幼崽形态 (=「牛羊僵尸全是小号版」, P 键重置后碰上成年体才恢复)。
            // 烘焙统一强制成年体静息态; 游戏每帧渲染前会自己重写这些字段, 无需还原。
            if (F_ISCHILD != null) F_ISCHILD.setBoolean(mr[0], false);
            if (F_ISRIDING != null) F_ISRIDING.setBoolean(mr[0], false);
            if (F_SWINGPROGRESS != null) F_SWINGPROGRESS.setFloat(mr[0], 0f);
            // M_SETLIVING (ModelBase.setLivingAnimations) 首参要求 EntityLivingBase, 伴随实体传不了;
            // 伴随的 3 个模型 (ModelDodSIVH/VenkrolSVBase/Top) 均未重写它 (ModelSRP 的 Entity 重载为空), 跳过无视觉差异
            if (M_SETLIVING != null && isLiving) invoke(mr[0], M_SETLIVING, entity, ls, la, partial);
            if (M_SETROT != null) invoke(mr[0], M_SETROT, ls, la, age, hy, hp, 0.0625f, entity);
        }
        GL11.glMatrixMode(GL11.GL_PROJECTION); GL11.glPushMatrix(); GL11.glLoadIdentity();
        GL11.glOrtho(-half, half, -half, half, 0.5f, 300f);
        GL11.glMatrixMode(GL11.GL_MODELVIEW); GL11.glPushMatrix(); GL11.glLoadIdentity();
        try {
            GL11.glTranslatef(0f, 0f, -150f);
            GL11.glRotatef(elevDeg, 1f, 0f, 0f);   // 俯仰采样 (外层): +90 顶视图 / -90 底视图, 相机绕模型中心俯仰
            GL11.glRotatef(viewDeg, 0f, 1f, 0f);   // 水平自旋 (内层): 视角差分
            GL11.glTranslatef(-cx, -cy, -cz);
            GL11.glScalef(-1f, -1f, 1f);
            // M_PRERENDER (RenderLivingBase.preRenderCallback) 接收者要求 RenderLivingBase;
            // RenderEntityBodyModel extends Render, 其 preRenderCallback 为空 —— 跳过 (变换链已在下面复刻)
            if (renderer instanceof net.minecraft.client.renderer.entity.RenderLivingBase) invoke(renderer, M_PRERENDER, entity, partial);
            GL11.glTranslatef(0f, -1.501f, 0f);
            callBindTexture(skin);
            gst(G_COLOR, 1f, 1f, 1f, 1f);    // 归一化当前颜色: Pre 时残留的是上一实体/层渲染的颜色 (TRANSPARENT_MODEL
                                             // profile 的 alpha 0.15、SRP 虚影衰减 alpha 等), 不归一化会烘出半透明/空 sprite
            gst(G_ENABLEALPHA);
            gst(G_ALPHAFUNC, GL11.GL_GREATER, 0.02f);   // 0.1 会丢掉怨灵半透明身体 (profile alpha 0.15 的线性边缘) 这类淡像素
            gst(G_COLORMASK, true, true, true, true);   // 清屏前强制可写 (轮廓/glow 渲染会留 colorMask false -> 清屏失效 -> 串贴图)
            gst(G_DISABLEBLEND);
            gst(G_ENABLEDEPTH);
            gst(G_DEPTHMASK, true);          // 层可能留 depthMask(false), 强制写深度
            gst(G_DISABLECULL);              // 与原版实体渲染一致 (doRender disableCull)
            gst(G_DISABLELIGHT);             // 原版实体模型不用 GL 光照 (亮度全来自 lightmap): 烘焙开光照会被帧末残留的光向染暗
            gst(G_ENABLETEX2D);
            gst(G_SETACTIVETEX, GL13.GL_TEXTURE1);
            gst(G_DISABLETEX2D);             // 单元 1 残留绑定/坐标会乘进 sprite (过暗/串色); 烘纯 albedo, 绘制时由 lightmap 调亮
            gst(G_SETACTIVETEX, GL13.GL_TEXTURE0);
            gst(G_DISABLEFOG);               // FBO 相机离模型 150 格, 世界雾会把模型整个染成天空色
            // 直接采样剔除后的模型 (先剔除再采样): billboard 与近处剔除后的外观一致, 烘焙/刷新更快,
            // 剪影更小 -> quad 更小填充更少; mode 切换由 reloadAll 清空 bbSets 重烘
            java.util.List<Object[]> failedComps = null;
            boolean compDepthCleared = false;
            for (Object[] mr : bakeModels) {
            if (onlyModel != null && mr[0] != onlyModel) continue;   // 多静态模型渲染器只渲染该皮肤对应的模型
            Object mEnt = mr.length > 2 ? mr[2] : entity;   // 伴随模型用伴随实体取皮肤 (类型正确 + 各用各的贴图)
            ResourceLocation mskin = modelSkin(mr[1], mEnt, st);
            if (mskin != null) callBindTexture(mskin);
            boolean comp = mr.length > 2;
            if (comp && !compDepthCleared) {
                // 伴随模型烘焙前清深度: 花蕊/触手不被父实体自身几何挡住 (调度柱花蕊在柱顶,
                // 柱体上端的须会把花蕊的侧面像素全部深度剔除 -> billboard 侧面看不到花蕊)
                GL11.glClear(GL11.GL_DEPTH_BUFFER_BIT);
                compDepthCleared = true;
            }
            if (comp) GL11.glPushMatrix();
            try {
                if (comp && posXF != null && F_RENDERYAW != null) {
                    // 伴随模型坐标相对伴随实体自身 (EntityBodyModel 每 tick 相对父实体定位, yaw 复制父实体),
                    // 平移到它在父实体模型设计系的位置: Δd = S·Ry(eyaw-180)·Δw (S=scale(-1,-1,1)), 16px/block
                    double wx = posXF.getDouble(mEnt) - posXF.getDouble(entity);
                    double wy = posYF.getDouble(mEnt) - posYF.getDouble(entity);
                    double wz = posZF.getDouble(mEnt) - posZF.getDouble(entity);
                    float eyaw = F_RENDERYAW.getFloat(entity);
                    float ce = (float) Math.cos(Math.toRadians(eyaw)), se = (float) Math.sin(Math.toRadians(eyaw));
                    GL11.glTranslatef((float) ((wx * ce + wz * se) * 16.0), (float) (-wy * 16.0), (float) ((wx * se - wz * ce) * 16.0));
                }
                invoke(mr[0], M_MODELRENDER, entity, ls, la, age, hy, hp, 0.0625f);
            } catch (Throwable t) {
                if (comp) {   // 伴随模型失败只跳过自身, 不拖垮父实体的 billboard
                    log("WARN", "companion model render skipped: " + mr[0].getClass().getSimpleName() + ": " + t);
                    if (failedComps == null) failedComps = new ArrayList<>(1);
                    failedComps.add(mr);
                } else throw t;
            } finally {
                if (comp) GL11.glPopMatrix();
            }
        }
        if (failedComps != null) st.allModels.removeAll(failedComps);
        // 层渲染器 (盔甲/手持物/怨灵半透明身体等) 烘进 sprite: 层在实体局部空间渲染, 与烘焙空间一致。
        // 旧版不烘层 -> 暮色森林怨灵只剩王冠 (身体 = LayerWraith 用 ghost.png 重渲主模型)、盔甲生物缺盔甲。
        // 逐层 try/catch: 某层失败只跳过该层, 不拖垮整个烘焙; 层可能改 GL 颜色, 每层前重新归一化。
        if (M_LAYERRENDER != null && renderer instanceof net.minecraft.client.renderer.entity.RenderLivingBase) {
            if (F_LAYERS == null) F_LAYERS = scanLayerRenderersField();
            List<?> layers = F_LAYERS == null ? null : (List<?>) F_LAYERS.get(renderer);
            if (layers != null) {
                for (Object layer : layers) {
                    try {
                        gst(G_COLOR, 1f, 1f, 1f, 1f);
                        gst(G_DEPTHMASK, true);
                        invoke(layer, M_LAYERRENDER, entity, ls, la, partial, age, hy, hp, 0.0625f);
                    } catch (Throwable t) {
                        if (st.bbLayerFails.add(layer.getClass().getSimpleName()))
                            log("WARN", "layer render skipped: " + layer.getClass().getSimpleName() + ": " + t);
                    }
                }
            }
        }
            if (DEBUG_BAKE_DUMP) {
            logTexState(renderer, "post-render");
            dumpBoundTexture(renderer, glGetInt(GL11.GL_TEXTURE_BINDING_2D));
        }
            if (copyToTex >= 0) {
            gst(G_BINDTEX, copyToTex);
            GL11.glCopyTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, 0, 0, res, res, 0);
        }
            if (readback != null) {
            GL11.glReadPixels(0, 0, res, res, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, readback);
        }
        } finally {
            GL11.glMatrixMode(GL11.GL_MODELVIEW); GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_PROJECTION); GL11.glPopMatrix();
            GL11.glMatrixMode(prevMatMode);
        }
    }

    /** 每渲染器皮肤解析 (伴随渲染器有自己的 getEntityTexture, 如花蕊 dodsivh.png / 冻结变体)。 */
    private ResourceLocation modelSkin(Object renderer, Object entity, RState st) throws Exception {
        Method m = st.texMethods.get(renderer);
        if (m == null) {
            m = findMethod(renderer.getClass(), new String[]{"func_110775_a", "getEntityTexture"}, 1);
            st.texMethods.put(renderer, m);
        }
        if (m == null) return null;
        Object loc = m.invoke(renderer, entity);
        return loc instanceof ResourceLocation ? (ResourceLocation) loc : null;
    }

    /** 伴随部件实体 (EntityBodyModel —— 4 阶调度柱的花蕊 / venkrolSV 底座 / 古系触手): 其渲染器是普通
     *  Render (不发 RenderLivingEvent), 剔除/隐形/billboard 都要挂靠在父实体 (调度柱) 的路径上。
     *  v1.9.3: 伴随模型**不再并入**父实体 sprite (花蕊只有 1-2 格, 并进 14m 的调度柱 sprite 会缩到
     *  几个像素看不见) —— 改为伴随实体**自己的 billboard**: 独立测量/烘焙 (用伴随渲染器自己的 RState),
     *  由父实体的 drawBillboard 在伴随实体自己的位置画独立 quad, 保持自身大小。 */
    private void handleCompanions(Object entity, RState st, boolean hidden, float partial) {
        if (C_BODYMODEL == null || F_BODY_PARENT == null) return;
        if (!st.compChecked) {
            st.compChecked = true;
            String cn = entity.getClass().getName();
            // EntityBodyModel 只被 nexus (调度柱花蕊/底座) 与 ancient (远古系触手) 使用
            st.compCapable = cn.contains(".nexus.") || cn.contains(".ancient.");
        }
        if (!st.compCapable) return;
        // 伴随列表按实体缓存 (见 compCache 注释): 渲染器共享, 列表绝不能共享
        Object[] cache = compCache.get(entity);
        List<Object[]> comps = cache == null ? null : (List<Object[]>) cache[0];
        if (comps == null) {
            comps = new ArrayList<>(1);
            scanCompanions(entity, comps);
            compCache.put(entity, new Object[]{comps, (long) clientFrame});
        } else if (comps.isEmpty() && clientFrame - (Long) cache[1] >= 20) {
            scanCompanions(entity, comps);   // 伴随全灭后每 20 帧重扫 (花蕊重生/新伴随)
            cache[1] = (long) clientFrame;
        }
        if (comps.isEmpty()) return;
        for (int i = comps.size() - 1; i >= 0; i--) {
            Object[] pair = (Object[]) comps.get(i);
            Object comp = pair[0], compRenderer = pair[1];
            try {
                if (F_ISDEAD.getBoolean(comp)) { comps.remove(i); compStates.remove(comp); continue; }
                // 渲染器共享状态: 只做 cull 补丁 + 全模型原表 (绝不能在这里按伴随过滤 allModels ——
                // 共享表每帧被不同伴随重过滤, 帧末延迟重烘会拿到别的伴随的模型: 花蕊烘进触手/反之)
                RState shared = states.get(compRenderer);
                if (shared == null) { shared = new RState(); states.put(compRenderer, shared); }
                if (!shared.patched) {
                    shared.patched = true;
                    patchRenderer(compRenderer, shared);   // 模型收集 + 剔除补丁 (mode 6 全隐 → 花蕊消失)
                }
                if (shared.compFullModels == null || (shared.compFullModels.isEmpty() && !shared.allModels.isEmpty())) {
                    shared.compFullModels = new ArrayList<>(shared.allModels);   // P 键总开关往返后自愈
                }
                // 每个伴随实体自己的 billboard 状态: 独立 bbSets/bbSize/过滤后的模型表
                // (渲染器持有花蕊/底座/顶盖 3 个模型字段, 全烘会叠加; venkrol 模型的动画方法
                // 对实体类型有强转, 只烘伴随自己的那个)
                RState cst = compStates.get(comp);
                if (cst == null) {
                    String want = companionModelName(comp);
                    if (want != null && want.isEmpty()) continue;   // 原版不渲染的伴随皮肤 (skin=1): 不建状态不 billboard
                    cst = new RState();
                    for (Object[] mr : shared.compFullModels) {
                        if (want == null || mr[0].getClass().getSimpleName().equals(want)) cst.allModels.add(mr);
                    }
                    cst.compDumpPending = true;   // 首烘导出 PNG 诊断花蕊可见性
                    compStates.put(comp, cst);
                }
                // 伴随自己的 billboard: 首次测量+烘焙, 之后按动态档刷新 (与父实体同一套质量档)。
                // 只在父实体被 billboard 时构建 (近处原版 3D 渲染用不到, 省一次测量/烘焙)
                if (hidden) {
                    if (cst.bbFailed && clientFrame >= cst.bbRetryFrame) cst.bbFailed = false;   // 冷却后重试 (与父实体同款)
                    ResourceLocation cskin = modelSkin(compRenderer, comp, cst);
                    if (cskin != null) {
                        BakedSet cset = cst.bbSets.get(cacheKey(cskin, 0L));
                        int cneed = viewsForQuality() + (billboardQuality >= 6 ? 2 : 0);
                        if (cset == null || cset.tex.length != cneed || cset.flatKind != flatKind()) {
                            bakeModelOverride = null;   // 伴随渲染器不换模型: 不继承父实体可能残留的覆盖
                            if (!cst.bbFailed) {   // 冷却期不重测 (测量 = 27 次 FBO 烘焙, 每帧重测是性能炸弹)
                                if (cst.bbSize <= 0) {
                                    measureSilhouette(comp, compRenderer, cst, cskin);
                                    cst.compDumpPending = true;   // 首烘导出 PNG 诊断花蕊可见性
                                }
                                if (!cst.bbFailed && cst.bbSize > 0) bakeSet(comp, compRenderer, cst, cskin, cacheKey(cskin, 0L), 0L, cneed, partial);
                            }
                        } else {
                            long iv = refreshIntervalMs();
                            refreshIfNeeded(comp, compRenderer, cst, partial, cacheKey(cskin, 0L), iv <= 0 ? 0 : Math.max(iv, 250));
                        }
                    }
                }
                if (M_SETINVISIBLE != null) M_SETINVISIBLE.invoke(comp, hidden);   // 隐藏 3D 模型 (billboard 由父实体代画; F3+B 碰撞箱随 setInvisible 一起隐藏)
            } catch (Throwable t) {
                log("WARN", "companion dropped: " + t);
                comps.remove(i);
                compStates.remove(comp);
            }
        }
    }

    /** EntityBodyModel 皮肤 -> 应使用的模型类名 (对应 RenderEntityBodyModel.renderModel 的 switch)。
     *  返回 "" = 原版不渲染该皮肤 (skin=1: 古系触手锚点实体, switch 无此 case), 必须跳过 ——
     *  旧版把它映射到 ModelDodSIVH (调度柱花蕊), 表现为「远古惧魔身上长出调度柱花蕊」。 */
    private String companionModelName(Object comp) {
        if (M_BODYSKIN == null) return null;
        try {
            int s = ((Number) M_BODYSKIN.invoke(comp)).intValue();
            if (s == 1) return "";
            if (s == 2) return "ModelVenkrolSVBase";
            if (s == 3) return "ModelVenkrolSVTop";
            return "ModelDodSIVH";   // 0/120 及其它
        } catch (Throwable t) { return null; }
    }

    /** 扫描父实体周围的 EntityBodyModel (parent == 本实体), 输出 {entity, renderer} 对。 */
    private void scanCompanions(Object entity, List<Object[]> out) {
        try {
            Object rm = renderManager();
            if (rm == null || M_GETRENDEROBJ == null || M_ENTITIESIN == null || M_GETBOUNDS == null || M_GROW == null) return;
            Object world = F_WORLD.get(entity);
            Object bb = invokeR(entity, M_GETBOUNDS);
            if (world == null || bb == null) return;
            Object area = invokeR(bb, M_GROW, 32.0);
            if (area == null) return;
            List<?> list = (List<?>) invokeR(world, M_ENTITIESIN, C_BODYMODEL, area);
            if (list == null) return;
            for (Object comp : list) {
                if (comp == null || F_BODY_PARENT.get(comp) != entity) continue;
                Object compRenderer = invokeR(rm, M_GETRENDEROBJ, comp);
                if (compRenderer == null) continue;
                out.add(new Object[]{comp, compRenderer});
                if (compAttachLogged.add(comp))   // 每个伴随实体只记一次 (每 20 帧重扫, 否则刷屏)
                    log("INFO", "companion body-model attached: " + compRenderer.getClass().getSimpleName());
            }
        } catch (Throwable t) {
            log("WARN", "companion scan failed: " + t);
        }
    }

    private Object renderManager() {
        if (renderManagerObj == null) {
            try {
                Object mc = callStatic(Class.forName("net.minecraft.client.Minecraft"), "func_71410_x", "getMinecraft");
                renderManagerObj = invokeR(mc, M_GETRENDERMANAGER);
            } catch (Throwable t) { return null; }
        }
        return renderManagerObj;
    }

    /** 衍生种 clone 实体? (EntityPCosmical.getCloneC —— 原版以 alpha 0.5 + 1.2x 渲染, billboard 需同样半透明) */
    private boolean isCloneEntity(Object entity) {
        if (M_GETCLONEC == null) return false;
        try { return (Boolean) M_GETCLONEC.invoke(entity); } catch (Throwable t) { return false; }
    }

    private static Field F_LAYERS;       // RenderLivingBase.layerRenderers (类型扫描解析, 与 SRG/映射名无关)

    /** 通用 billboard 自动兼容 (其他模组/原版实体)。全部满足才启用:
     *  ① allEntities=false 时实体类非原版 (net.minecraft./net.minecraftforge. 开头不碰);
     *     true 时原版生物也覆盖 (玩家始终排除 —— 名字牌/皮肤层)
     *  ② 渲染器是 RenderLivingBase (只有它发 RenderLivingEvent.Pre 进本管线 —— 普通 Render
     *     子类如 SRP 伴随渲染器不发此事件, 无法自动覆盖, 仍走伴随专属路径)
     *  ③ 主模型是 ModelBase (bakeOnce 走 ModelBase.render 烘焙)
     *  ④ allEntities=false 时渲染器不能有 LayerRenderer (手持物/盔甲/鞍/羊毛等层不参与烘焙,
     *     距离下会从 sprite 凭空消失); true 时放开层限制以覆盖人形生物
     *  资格按渲染器缓存 (调用方 genChecked/genOk), 失败同样缓存, 之后每帧零开销。 */
    private boolean genericBillboardOk(Object renderer, Object entity) {
        if (entity == null || renderer == null) return false;
        if (entity instanceof net.minecraft.entity.player.EntityPlayer) return false;
        if (!allEntities && isVanillaEntityClass(entity.getClass().getName())) return false;
        if (!(renderer instanceof net.minecraft.client.renderer.entity.RenderLivingBase)) return false;
        try {
            Field mainModelF = field(renderer.getClass(), "field_77045_g", "mainModel");
            Object mainModel = mainModelF == null ? null : mainModelF.get(renderer);
            if (!(mainModel instanceof ModelBase)) return false;   // 无 ModelBase 主模型, 烘焙无从下手
            if (!allEntities) {   // 白名单模式才做层检查 (allEntities 模式放开层限制以覆盖人形生物)
                if (F_LAYERS == null) F_LAYERS = scanLayerRenderersField();
                if (F_LAYERS != null) {
                    List<?> layers = (List<?>) F_LAYERS.get(renderer);
                    if (layers != null && !layers.isEmpty()) return false;
                }
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 扫描 RenderLivingBase 的 layerRenderers 字段 (按类型匹配, 与 SRG/映射名无关;
     *  类字面量 + getDeclaredFields 不触发 <clinit>, 离线测试安全 —— 其 <clinit> 会建 GL 纹理)。 */
    static Field scanLayerRenderersField() {
        try {
            Field fallback = null;
            for (Field f : net.minecraft.client.renderer.entity.RenderLivingBase.class.getDeclaredFields()) {
                if (f.getType() != List.class || java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                if (f.getGenericType().toString().contains("LayerRenderer")) return f;
                if (fallback == null) fallback = f;
            }
            return fallback;
        } catch (Throwable t) {
            return null;   // 解析失败 = 跳过层检查 (保守起见不因元数据问题禁用 billboard)
        }
    }

    /** 原版/Forge 类路径前缀 (通用通道排除用)。 */
    static boolean isVanillaEntityClass(String cn) {
        return cn.startsWith("net.minecraft.") || cn.startsWith("net.minecraftforge.");
    }

    /** 视角 i 的水平自旋角 (vertical 时末尾 2 张是顶/底视图, 自旋 0)。 */
    private static float viewDeg(BakedSet s, int i) {
        return viewDegOf(i, s.tex.length, s.vertical);
    }

    /** 视角 i 的俯仰采样角: 0=水平, +90=顶视图 (相机在模型上方), -90=底视图。 */
    private static float viewElev(BakedSet s, int i) {
        return viewElevOf(i, s.tex.length, s.vertical);
    }

    private static float viewDegOf(int i, int need, boolean vertical) {
        int nh = vertical ? need - 2 : need;
        return i < nh ? i * (360f / nh) : 0f;
    }

    private static float viewElevOf(int i, int need, boolean vertical) {
        if (!vertical) return 0f;
        if (i == need - 2) return 90f;
        if (i == need - 1) return -90f;
        return 0f;
    }

    /** 解析实体当前皮肤 (getEntityTexture 可能按实体 getSkin() 返回不同 ResourceLocation)。 */
    private ResourceLocation resolveSkin(Object renderer, Object entity, RState st) throws Exception {
        if (st.bbTexMethod == null) {
            st.bbTexMethod = findMethod(renderer.getClass(), new String[]{"func_110775_a", "getEntityTexture"}, 1);
        }
        if (st.bbTexMethod == null) return null;
        Object loc = st.bbTexMethod.invoke(renderer, entity);
        return loc instanceof ResourceLocation ? (ResourceLocation) loc : null;
    }

    private void callBindTexture(ResourceLocation loc) throws Exception {
        if (textureManager == null) {
            Object mc = callStatic(Class.forName("net.minecraft.client.Minecraft"), "func_71410_x", "getMinecraft");
            textureManager = invokeR(mc, M_GETTEXTUREMANAGER);
        }
        if (textureManager == null) throw new IllegalStateException("texture manager unavailable");
        invoke(textureManager, M_BINDTEXTURE, loc);
    }

    private static Object invokeR(Object target, Method m, Object... args) throws Exception {
        if (m == null) return null;
        try { return m.invoke(target, args); } catch (java.lang.reflect.InvocationTargetException e) { throw e; }
    }

    private static void invoke(Object target, Method m, Object... args) throws Exception {
        if (m == null) return;
        m.invoke(target, args);
    }

    // ================= 按键 =================

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent e) {
        if (e.phase != TickEvent.Phase.END || keyMode == null) return;
        try {
            Boolean pressed = (Boolean) callInstance(keyMode, "func_151468_f", "isPressed");
            if (pressed != null && pressed) {
                boolean shift = isShiftDown();
                boolean ctrl = isCtrlDown();
                if (ctrl && shift) {
                    billboardQuality = (billboardQuality + 1) % 11;
                    if (cfg != null) { try { cfg.get("billboard", "billboardQuality", 2).set(billboardQuality); cfg.save(); } catch (Throwable ignored) {} }
                    // 质量变化 -> 视角数变化: 丢弃全部皮肤缓存, 各皮肤下次绘制时懒重烘
                    for (RState st : states.values()) {
                        for (BakedSet s : st.bbSets.values()) deleteBbTex(s.tex);
                        st.bbSets.clear();
                    }
                    chatL("modellite.chat.quality", "Billboard quality: %s (%s)", billboardQuality, qualityName(billboardQuality));
                } else if (ctrl) {
                    billboardDistance = nextBillboardDistance(billboardDistance);
                    if (cfg != null) { try { cfg.get("billboard", "billboardDistance", 32.0).set(billboardDistance); cfg.save(); } catch (Throwable ignored) {} }
                    chatL("modellite.chat.distance", "Billboard range: §a%s§f", distName(billboardDistance));
                } else if (shift) {
                    setMerge(!mergeMode);
                } else if (mergeMode) {
                    setMerge(false);   // O = 回到尺寸剔除
                } else {
                    int next = (mode + 1) % 7;          // 0=禁用 1=关节 2=小件+叶 3=末梢 4=四肢 5=躯干 6=全隐
                    setMode(next);
                    chatL("modellite.chat.mode", "mode %s (%s), %s parts hidden", next, modeName(next), partsHiddenGlobal);
                }
            }
            Boolean pl = (Boolean) callInstance(keyLod, "func_151468_f", "isPressed");
            if (pl != null && pl) {
                setEnabled(!modEnabled);
                if (modEnabled) chatL("modellite.chat.enabled", "§aEnabled§f (cull / LOD / merge / billboard all active)");
                else chatL("modellite.chat.disabled", "§cFully disabled§f (vanilla rendering restored, press P to re-enable)");
            }
        } catch (Throwable t) {
            log("ERROR", "keybind handling failed: " + t);
        }
    }

    private void setMode(int newMode) {
        this.mode = newMode;
        if (cfg != null) { try { cfg.get("general", "mode", 2).set(newMode); cfg.save(); } catch (Throwable ignored) {} }
        reloadAll();
    }

    private void setMerge(boolean on) {
        this.mergeMode = on;
        if (cfg != null) { try { cfg.get("merge", "mergeMode", true).set(on); cfg.save(); } catch (Throwable ignored) {} }
        reloadAll();
        if (on) chatL("modellite.chat.merge.on", "Model merge §aON§f (takes effect after %s frames, zero visual change; press O to return to size culling)", observeFrames);
        else chatL("modellite.chat.merge.off", "Model merge §cOFF§f (press O for size culling mode %s)", mode);
    }

    /** 总开关 (P 键): 关闭 = 还原一切修改 (含伴随实体隐身) 并放行原版渲染; 开启 = 全量重新补丁。 */
    private void setEnabled(boolean on) {
        this.modEnabled = on;
        if (cfg != null) { try { cfg.get("general", "enabled", true).set(on); cfg.save(); } catch (Throwable ignored) {} }
        if (!on) {
            // 伴随实体在 billboard 时被 setInvisible(true) 隐藏: 关闭后必须恢复, 否则花蕊等永远消失
            if (M_SETINVISIBLE != null) {
                for (Object[] cache : compCache.values()) {
                    List<?> comps = (List<?>) cache[0];
                    for (Object p : comps) {
                        try { M_SETINVISIBLE.invoke(((Object[]) p)[0], false); } catch (Throwable ignored) {}
                    }
                }
            }
            bbQueue.clear();
        }
        reloadAll();   // 还原 LOD/合并/剔除 + 释放烘焙贴图; 开启时重新补丁 (受 modEnabled 守卫)
        log("INFO", "mod " + (on ? "enabled" : "disabled") + " (P key)");
    }

    /** 全量还原并重新应用 (模式 / 合并切换)。 */
    private void reloadAll() {
        clearPendingBakes();   // 异步精测作废 (质量/模式变了, 旧窗口/旧套全部重采)
        for (RState st : states.values()) {
            try { restoreLod(null, st); } catch (Throwable ignored) {}
            try { restoreMerge(st); } catch (Throwable ignored) {}      // 先于 restoreSizeCull (dropped 依赖 cubeBackup)
            try { restoreSizeCull(st); } catch (Throwable ignored) {}
            st.allParts.clear();
            st.allModels.clear();
            st.partNames.clear();
            st.observe.clear();
            st.changed.clear();
            st.frames = 0;
            st.mergeFailed = false;
            st.patched = false;
            // 剔除状态变了 -> 已烘贴图/剪影按新状态重烘 (先剔除再采样)
            for (BakedSet s : st.bbSets.values()) deleteBbTex(s.tex);
            st.bbSets.clear();
            st.bbSize = -1f;
            st.bbEmptyStreak = 0;
            st.bbEmptyLogged.clear();
            st.compMerged = false;
            st.compFullModels = null;   // 伴随渲染器重新补丁后模型表会重建, 旧备份作废
        }
        modelsPatchedGlobal = 0;
        partsHiddenGlobal = 0;
        announced = false;
        mergeAnnounced = false;
        compCache.clear();   // 伴随列表按实体重建 (mode/质量变了, 伴随渲染器也要重新补丁+重烘)
        for (RState cst : compStates.values()) {
            for (BakedSet s : cst.bbSets.values()) deleteBbTex(s.tex);
            cst.bbSets.clear();
        }
        compStates.clear();   // 伴随 billboard 状态按实体重建 (各自几何窗口独立, 与渲染器状态解耦)
        // 立即对所有已知渲染器重新补丁 (总开关关闭时只还原, 不重新补丁)
        if (modEnabled) {
            for (Object r : patchedRenderers.toArray()) {
                RState st = states.get(r);
                if (st == null || st.patched) continue;
                st.patched = true;
                patchRenderer(r, st);
            }
        }
        log("INFO", "reloaded: enabled=" + modEnabled + ", mode=" + mode + ", merge=" + mergeMode);
    }

    private void restoreSizeCull(RState st) {
        for (Map.Entry<Object, Boolean> en : st.showBackup.entrySet()) {
            if (F_SHOWMODEL != null) { try { F_SHOWMODEL.set(en.getKey(), en.getValue()); } catch (Exception ignored) {} }
        }
        for (Map.Entry<Object, List<Object>> en : st.cubeBackup.entrySet()) {
            List<Object> live = getCubes(en.getKey());
            if (live != null) { live.clear(); live.addAll(en.getValue()); }
            if (F_COMPILED != null) { try { F_COMPILED.set(en.getKey(), false); } catch (Exception ignored) {} }
        }
        st.showBackup.clear();
        st.cubeBackup.clear();
    }

    // ================= 工具: 模型结构 =================

    private List<Object> getCubes(Object part) {
        try { return (List<Object>) F_CUBELIST.get(part); } catch (Exception e) { return null; }
    }

    private List<Object> getChildren(Object part) {
        try { return (List<Object>) F_CHILDMODELS.get(part); } catch (Exception e) { return null; }
    }

    private void addChild(Object parent, Object child) {
        try {
            parent.getClass().getMethod("func_78792_a", parent.getClass()).invoke(parent, child);
        } catch (Exception e) {
            // 兜底: 直接操作 childModels 列表
            try {
                List<Object> kids = getChildren(parent);
                if (kids == null) {
                    kids = new ArrayList<>();
                    F_CHILDMODELS.set(parent, kids);
                }
                kids.add(child);
            } catch (Exception ignored) {}
        }
    }

    private void removeFromChildren(Object parent, Object child) {
        try {
            List<?> kids = getChildren(parent);
            if (kids != null) kids.remove(child);
        } catch (Exception ignored) {}
    }

    private float[] readRot(Object part) {
        try {
            return new float[]{F_ROTPX.getFloat(part), F_ROTPY.getFloat(part), F_ROTPZ.getFloat(part)};
        } catch (Exception e) { return new float[3]; }
    }

    private void writeRot(Object part, float x, float y, float z) {
        try {
            F_ROTPX.setFloat(part, x); F_ROTPY.setFloat(part, y); F_ROTPZ.setFloat(part, z);
        } catch (Exception ignored) {}
    }

    private float[] readAng(Object part) {
        try {
            return new float[]{F_ROTX.getFloat(part), F_ROTY.getFloat(part), F_ROTZ.getFloat(part),
                    F_OFFX.getFloat(part), F_OFFY.getFloat(part), F_OFFZ.getFloat(part)};
        } catch (Exception e) { return null; }
    }

    private float[] readOff(Object part) {
        try {
            return new float[]{F_OFFX.getFloat(part), F_OFFY.getFloat(part), F_OFFZ.getFloat(part)};
        } catch (Exception e) { return null; }
    }

    /** 读 6 个角度到 out (无分配); 失败返回 false。 */
    private boolean readAngInto(Object p, float[] out) {
        try {
            out[0] = F_ROTX.getFloat(p); out[1] = F_ROTY.getFloat(p); out[2] = F_ROTZ.getFloat(p);
            out[3] = F_OFFX.getFloat(p); out[4] = F_OFFY.getFloat(p); out[5] = F_OFFZ.getFloat(p);
            return true;
        } catch (Exception e) { return false; }
    }

    /** 当前 6 角度与 base 是否有差异 (无分配, SRG 直接读)。 */
    private boolean angChanged(Object p, float[] base) {
        try {
            if (Math.abs(F_ROTX.getFloat(p) - base[0]) > 1e-6f) return true;
            if (Math.abs(F_ROTY.getFloat(p) - base[1]) > 1e-6f) return true;
            if (Math.abs(F_ROTZ.getFloat(p) - base[2]) > 1e-6f) return true;
            if (Math.abs(F_OFFX.getFloat(p) - base[3]) > 1e-6f) return true;
            if (Math.abs(F_OFFY.getFloat(p) - base[4]) > 1e-6f) return true;
            if (Math.abs(F_OFFZ.getFloat(p) - base[5]) > 1e-6f) return true;
            return false;
        } catch (Exception e) { return false; }
    }

    private boolean isInvisibleJoint(String fieldName, Object part) {
        if (fieldName == null) return false;
        String n = fieldName.toLowerCase();
        if (!matches(n, alwaysHide)) return false;
        Integer mx = maxDim(part);
        return mx != null && mx <= 1;
    }

    private Integer maxDim(Object part) {
        List<?> cubes = getCubes(part);
        if (cubes == null || cubes.isEmpty()) return null;
        int mx = 0;
        try {
            for (Object b : cubes) {
                if (b == null) continue;
                Float x1 = fget(b, "field_78252_a", "posX1");
                Float y1 = fget(b, "field_78250_b", "posY1");
                Float z1 = fget(b, "field_78251_c", "posZ1");
                Float x2 = fget(b, "field_78248_d", "posX2");
                Float y2 = fget(b, "field_78249_e", "posY2");
                Float z2 = fget(b, "field_78246_f", "posZ2");
                if (x1 == null || y1 == null || z1 == null || x2 == null || y2 == null || z2 == null) return null;
                int dx = Math.round(x2 - x1), dy = Math.round(y2 - y1), dz = Math.round(z2 - z1);
                mx = Math.max(mx, Math.max(dx, Math.max(dy, dz)));
            }
        } catch (Exception e) { return null; }
        return mx;
    }

    // ================= 工具: 盒子顶点变换 =================

    /** 对一批 ModelBox 的全部顶点施加变换 v' = R·v + t (同时更新 quad 持有的副本)。 */
    private void transformBoxes(List<Object> boxes, float[] m) {
        float[] R = new float[]{m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7], m[8]};
        float[] t = new float[]{m[9], m[10], m[11]};
        for (Object b : boxes) transformBox(b, R, t);
    }

    private void transformBox(Object box, float[] R, float[] t) {
        try {
            Object[] verts = (Object[]) F_BOXVERTS.get(box);
            if (verts != null) for (Object v : verts) moveVert(v, R, t);
            Object[] quads = (Object[]) F_BOXQUADS.get(box);
            if (quads != null) {
                for (Object q : quads) {
                    if (q == null) continue;
                    Object[] qv = (Object[]) F_QUADVERTS.get(q);
                    if (qv == null) continue;
                    for (Object v : qv) moveVert(v, R, t);
                }
            }
        } catch (Exception ignored) {}
    }

    private void moveVert(Object vert, float[] R, float[] t) {
        try {
            Object v = F_VERTVEC.get(vert);   // Vec3d
            if (v == null) return;
            double x = V3X.getDouble(v), y = V3Y.getDouble(v), z = V3Z.getDouble(v);
            double nx = R[0] * x + R[1] * y + R[2] * z + t[0];
            double ny = R[3] * x + R[4] * y + R[5] * z + t[1];
            double nz = R[6] * x + R[7] * y + R[8] * z + t[2];
            F_VERTVEC.set(vert, new Vec3d(nx, ny, nz));
        } catch (Exception ignored) {}
    }

    // ================= 工具: 3x3 矩阵 =================

    private static float[] ident3() {
        return new float[]{1, 0, 0, 0, 1, 0, 0, 0, 1};
    }

    private static float[] matMul(float[] a, float[] b) {
        float[] r = new float[9];
        for (int i = 0; i < 3; i++)
            for (int j = 0; j < 3; j++) {
                float s = 0;
                for (int k = 0; k < 3; k++) s += a[i * 3 + k] * b[k * 3 + j];
                r[i * 3 + j] = s;
            }
        return r;
    }

    private static float[] matVec(float[] a, float[] v) {
        return new float[]{
                a[0] * v[0] + a[1] * v[1] + a[2] * v[2],
                a[3] * v[0] + a[4] * v[1] + a[5] * v[2],
                a[6] * v[0] + a[7] * v[1] + a[8] * v[2]};
    }

    private static float[] addVec(float[] a, float[] b) {
        return new float[]{a[0] + b[0], a[1] + b[1], a[2] + b[2]};
    }

    private static float[] negVec(float[] a) {
        return new float[]{-a[0], -a[1], -a[2]};
    }

    private static float[] transpose3(float[] m) {
        return new float[]{m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8]};
    }

    /** R = Rz(c)·Ry(b)·Rx(a) (与 GlStateManager rotate 调用顺序一致)。 */
    private static float[] eulerXYZ(float a, float b, float c) {
        float ca = (float) Math.cos(a), sa = (float) Math.sin(a);
        float cb = (float) Math.cos(b), sb = (float) Math.sin(b);
        float cc = (float) Math.cos(c), sc = (float) Math.sin(c);
        // Rx
        float[] Rx = {1, 0, 0, 0, ca, -sa, 0, sa, ca};
        // Ry
        float[] Ry = {cb, 0, sb, 0, 1, 0, -sb, 0, cb};
        // Rz
        float[] Rz = {cc, -sc, 0, sc, cc, 0, 0, 0, 1};
        return matMul(Rz, matMul(Ry, Rx));
    }

    // ================= 工具: 通用 =================

    private void initPosFields(Object entity) {
        for (Class<?> k = entity.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
            if (k.getName().equals("net.minecraft.entity.Entity")) {
                posXF = field(k, "field_70165_t", "posX");
                posYF = field(k, "field_70163_u", "posY");
                posZF = field(k, "field_70161_v", "posZ");
                return;
            }
        }
    }

    private Object player() {
        try {
            Object mc = callStatic(Class.forName("net.minecraft.client.Minecraft"), "func_71410_x", "getMinecraft");
            Field pf = field(mc.getClass(), "field_71439_g", "player");
            return pf == null ? null : pf.get(mc);
        } catch (Throwable t) { return null; }
    }

    private boolean prefixEnabled(String className) {
        for (String p : enabledPrefixes) {
            if (p != null && !p.isEmpty() && className.startsWith(p)) return true;
        }
        return false;
    }

    private static boolean matches(String lowerName, String[] tokens) {
        for (String t : tokens) {
            if (t != null && !t.isEmpty() && lowerName.contains(t.toLowerCase())) return true;
        }
        return false;
    }

    private static Float fget(Object o, String... names) {
        Field f = field(o.getClass(), names);
        if (f == null) return null;
        try { Object v = f.get(o); return v instanceof Float ? (Float) v : null; }
        catch (Exception e) { return null; }
    }

    private static Field field(Class<?> c, String... names) {
        for (String n : names) {
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                try {
                    Field f = k.getDeclaredField(n);
                    f.setAccessible(true);
                    return f;
                } catch (Exception ignored) {}
            }
        }
        return null;
    }

    /** 按方法名 + 参数个数查找 (兼容协变重写), 沿父类链。 */
    private static Method findMethod(Class<?> c, String[] names, int paramCount) {
        for (String n : names) {
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                for (Method m : k.getDeclaredMethods()) {
                    if (m.getName().equals(n) && m.getParameterTypes().length == paramCount) {
                        m.setAccessible(true);
                        return m;
                    }
                }
            }
        }
        return null;
    }

    /** 按方法名 + 参数个数 + 全部参数都是 float 查找 (重载消歧, 如 color(FFFF))。 */
    private static Method findMethodFloatParams(Class<?> c, String[] names, int paramCount) {
        for (String n : names) {
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                for (Method m : k.getDeclaredMethods()) {
                    if (!m.getName().equals(n) || m.getParameterTypes().length != paramCount) continue;
                    boolean allFloat = true;
                    for (Class<?> pt : m.getParameterTypes()) if (pt != float.class) { allFloat = false; break; }
                    if (allFloat) { m.setAccessible(true); return m; }
                }
            }
        }
        return null;
    }

    /** 调 GlStateManager 静态方法 (缓存同步的唯一合法入口)。 */
    private static void gst(Method m, Object... args) {
        if (m == null) return;
        try { m.invoke(null, args); } catch (Throwable ignored) {}
    }

    private static Object callStatic(Class<?> c, String... names) throws Exception {
        NoSuchMethodException last = null;
        for (String n : names) {
            try { return c.getMethod(n).invoke(null); }
            catch (NoSuchMethodException e) { last = e; }
        }
        throw last;
    }

    private static Object callInstance(Object o, String... names) throws Exception {
        NoSuchMethodException last = null;
        for (String n : names) {
            try { return o.getClass().getMethod(n).invoke(o); }
            catch (NoSuchMethodException e) { last = e; }
        }
        throw last;
    }

    private void chat(String msg) {
        try {
            Object mc = callStatic(Class.forName("net.minecraft.client.Minecraft"),
                    "func_71410_x", "getMinecraft");
            Field pf = field(mc.getClass(), "field_71439_g", "player");
            if (pf == null) { log("WARN", "player field not found"); return; }
            Object player = pf.get(mc);
            Object comp = Class.forName("net.minecraft.util.text.TextComponentString")
                    .getConstructor(String.class).newInstance(msg);
            Class<?> icc = Class.forName("net.minecraft.util.text.ITextComponent");
            player.getClass().getMethod("func_145747_a", icc).invoke(player, comp);
        } catch (Throwable t) {
            log("WARN", "chat failed (" + t + "): " + msg);
        }
    }

    private static boolean isShiftDown() {
        try {
            Class<?> kb = Class.forName("org.lwjgl.input.Keyboard");
            return (Boolean) kb.getMethod("isKeyDown", int.class).invoke(null, 42);   // KEY_LSHIFT
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isCtrlDown() {
        try {
            Class<?> kb = Class.forName("org.lwjgl.input.Keyboard");
            java.lang.reflect.Method m = kb.getMethod("isKeyDown", int.class);
            return (Boolean) m.invoke(null, 29) || (Boolean) m.invoke(null, 157);   // KEY_LCONTROL / KEY_RCONTROL
        } catch (Throwable t) {
            return false;
        }
    }

    private static double nextBillboardDistance(double cur) {
        for (int i = 0; i < BB_DIST_LADDER.length; i++) {
            if (BB_DIST_LADDER[i] == cur) return BB_DIST_LADDER[(i + 1) % BB_DIST_LADDER.length];
        }
        return 32;
    }

    private static final String[] MODE_NAMES_EN = {"disabled", "joints only", "small parts + tips",
            "tips shortened", "limbs gone", "torso only", "all hidden"};
    private static final String[] QUALITY_NAMES_EN = {"invisible", "flat color", "flat silhouette",
            "1 view static", "2 views static", "4 views static", "8 views static", "4 views / 2s cycle",
            "8 views / 5 tick", "8 views / 1 tick", "8 views / 1 tick HD"};

    private static String distName(double d) {
        if (d == 0) return tr("modellite.dist.always", "always on");
        if (d < 0) return tr("modellite.dist.off", "disabled");
        return tr("modellite.dist.m", "%s m and beyond", (int) d);
    }

    private static String qualityName(int q) {
        return tr("modellite.quality." + q, QUALITY_NAMES_EN[Math.min(Math.max(q, 0), 10)]);
    }

    private static String modeName(int m) {
        return tr("modellite.mode." + m, MODE_NAMES_EN[Math.min(Math.max(m, 0), 6)]);
    }

    private void log(String lv, String msg) {
        if ("DEBUG".equals(lv) && !debugLog) return;   // 刷屏级明细 (每套装/每渲染器) 默认关, config debugLog=true 打开
        String line = new SimpleDateFormat("HH:mm:ss").format(new Date()) + " [" + lv + "] " + msg;
        System.out.println("[ModelLite] " + line);
        if (logw != null) { logw.println(line); logw.flush(); }
    }

    /** 本地化 (assets/modellite/lang/zh_CN.lang / en_US.lang, 中英): 走游戏 I18n。
     *  仿匠魂强化写法: lang 文件大写命名 (jar 无 pack.mcmeta → FML dummy meta = pack_format 2
     *  → LegacyV2Adapter.fudgePath 把 lang/zh_cn.lang 转成大写查找), 直接 I18n.format 即可。
     *  反射调用是因为手工 javac 构建无 reobf 步骤 (直接 import 运行时是 SRG 名会 NoSuchMethodError)。
     *  key 未解析到 (理论不发生) 时用英文 fallback, 参数统一在此填充。 */
    private static String tr(String key, String fallback, Object... args) {
        String template = fallback;
        try {
            if (M_I18N == null) M_I18N = findMethod(Class.forName("net.minecraft.client.resources.I18n"),
                    new String[]{"func_135052_a", "format"}, 2);
            if (M_I18N != null) {
                Object r = M_I18N.invoke(null, key, args);
                if (r instanceof String) {
                    String s = (String) r;
                    if (!s.isEmpty() && !s.equals(key)) template = s;   // I18n 已填充占位符
                }
            }
        } catch (Throwable t) {
            M_I18N = null;   // 调用失败 (无 locale): 下次重试解析, 走 fallback
        }
        if (template == fallback && args.length > 0) {   // I18n 未解析到: fallback 模板在此填充
            try { template = String.format(fallback, args); } catch (Throwable ignored) {}
        }
        return template;
    }

    /** 带模组前缀的本地化聊天提示。 */
    private void chatL(String key, String fallback, Object... args) {
        chat(tr("modellite.prefix", "§a[Featherweight]§f ") + tr(key, fallback, args));
    }
}
