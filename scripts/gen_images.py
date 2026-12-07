"""生成 Spring Cloud Gateway 深度博客的架构配图。

全部使用 matplotlib 绘制，输出 PNG 到 images/ 目录。
配色遵循中文技术博客的可读性习惯：主色深蓝、强调橙、辅助灰。
"""
import os
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.patches import FancyBboxPatch, FancyArrowPatch, Circle
from matplotlib.lines import Line2D

# ---------------- 全局样式 ----------------
plt.rcParams["font.sans-serif"] = ["Microsoft YaHei", "SimHei"]
plt.rcParams["axes.unicode_minus"] = False
plt.rcParams["figure.dpi"] = 130
plt.rcParams["savefig.dpi"] = 130

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "images")
os.makedirs(OUT, exist_ok=True)

C_MAIN = "#1f4e79"     # 主色 深蓝
C_MAIN_L = "#dce9f7"   # 主色浅底
C_ACCENT = "#c55a11"   # 强调 橙
C_ACCENT_L = "#fbe5d6"
C_GREEN = "#2e7d32"
C_GREEN_L = "#e3f2e0"
C_PURPLE = "#6a1b9a"
C_PURPLE_L = "#f0e4f7"
C_GRAY = "#5a5a5a"
C_GRAY_L = "#f0f0f0"
C_BORDER = "#2c3e50"


def box(ax, x, y, w, h, text, fc, ec, fs=10, bold=False, tc="#1a1a1a", radius=0.012, lw=1.4):
    """画一个圆角矩形文本框，返回其中心坐标。"""
    p = FancyBboxPatch((x, y), w, h,
                       boxstyle=f"round,pad=0,rounding_size={radius}",
                       linewidth=lw, edgecolor=ec, facecolor=fc, zorder=2)
    ax.add_patch(p)
    ax.text(x + w / 2, y + h / 2, text, ha="center", va="center",
            fontsize=fs, color=tc, zorder=3,
            fontweight="bold" if bold else "normal", linespacing=1.5)
    return x + w / 2, y + h / 2


def arrow(ax, p1, p2, label="", color=C_BORDER, style="-|>", lw=1.6, rad=0.0,
          fs=8.5, lofs=8.5, lcolor=None, ls="-", zorder=1):
    """画一条带可选标签的箭头。"""
    ax.add_patch(FancyArrowPatch(p1, p2, arrowstyle=style, mutation_scale=13,
                                 linewidth=lw, color=color, zorder=zorder,
                                 linestyle=ls,
                                 connectionstyle=f"arc3,rad={rad}"))
    if label:
        mx, my = (p1[0] + p2[0]) / 2, (p1[1] + p2[1]) / 2
        if abs(p2[0] - p1[0]) > abs(p2[1] - p1[1]):
            my += 0.028
        else:
            mx += 0.03
        ax.text(mx, my, label, ha="center", va="center", fontsize=fs,
                color=lcolor or color, zorder=4,
                bbox=dict(boxstyle="round,pad=0.22", fc="white", ec="none", alpha=0.92))


def new_ax(w=12, h=7):
    fig, ax = plt.subplots(figsize=(w, h))
    ax.set_xlim(0, 1)
    ax.set_ylim(0, 1)
    ax.axis("off")
    return fig, ax


def save(fig, name):
    path = os.path.join(OUT, name)
    fig.savefig(path, bbox_inches="tight", facecolor="white", pad_inches=0.28)
    plt.close(fig)
    print("saved:", name)


# ============================================================
# 图 1：整体架构与请求流向
# ============================================================
def fig1():
    fig, ax = new_ax(12.5, 7.2)
    ax.text(0.5, 0.965, "Spring Cloud Gateway 整体架构与请求处理链路",
            ha="center", va="center", fontsize=15, fontweight="bold", color=C_MAIN)

    # 客户端层
    box(ax, 0.03, 0.78, 0.16, 0.10, "客户端\nWeb / App / 小程序", C_GRAY_L, C_GRAY, fs=9.5)
    box(ax, 0.03, 0.63, 0.16, 0.10, "外部系统\n第三方调用", C_GRAY_L, C_GRAY, fs=9.5)

    # 网关主体
    ax.add_patch(FancyBboxPatch((0.245, 0.06), 0.50, 0.86,
                                boxstyle="round,pad=0.006,rounding_size=0.015",
                                linewidth=2.2, edgecolor=C_MAIN, facecolor="#f7fbff", zorder=1))
    ax.text(0.495, 0.885, "Spring Cloud Gateway（Netty 响应式栈）",
            ha="center", va="center", fontsize=11.5, fontweight="bold", color=C_MAIN)

    # 网关内部层次
    box(ax, 0.275, 0.755, 0.44, 0.095,
        "① 路由断言（Predicate）\nPath / Method / Header / Cookie / Query",
        C_MAIN_L, C_MAIN, fs=9.5)
    box(ax, 0.275, 0.625, 0.44, 0.095,
        "② 过滤器链（Filter）\nGlobalFilter + GatewayFilter + 内置 FilterFactory",
        C_ACCENT_L, C_ACCENT, fs=9.5)
    box(ax, 0.275, 0.495, 0.44, 0.095,
        "③ 负载均衡（lb://）\nSpring Cloud LoadBalancer 轮询",
        C_PURPLE_L, C_PURPLE, fs=9.5)
    box(ax, 0.275, 0.365, 0.44, 0.095,
        "④ 转发（Routing）\nReactor Netty HttpClient",
        C_GREEN_L, C_GREEN, fs=9.5)
    box(ax, 0.275, 0.235, 0.44, 0.095,
        "⑤ 横切能力\n鉴权 / 限流 / 熔断降级 / 重试 / 日志",
        C_MAIN_L, C_MAIN, fs=9.5)

    arrow(ax, (0.19, 0.83), (0.275, 0.80), "HTTP 请求")
    arrow(ax, (0.19, 0.68), (0.275, 0.68), "")

    # 下游服务
    box(ax, 0.80, 0.74, 0.17, 0.12, "订单服务\norder-service", C_GRAY_L, C_GRAY, fs=9)
    box(ax, 0.80, 0.57, 0.17, 0.12, "商品服务\nproduct-service", C_GRAY_L, C_GRAY, fs=9)
    box(ax, 0.80, 0.40, 0.17, 0.12, "用户服务\nuser-service", C_GRAY_L, C_GRAY, fs=9)
    box(ax, 0.80, 0.23, 0.17, 0.12, "WebSocket\n长连接服务", C_GRAY_L, C_GRAY, fs=9)

    # 转发：从「④ 转发」框右侧引出，四条线各自走不同高度，避免交叉
    src_x, src_y = 0.715, 0.4125
    for idx, (ty, label) in enumerate([(0.80, "订单"), (0.63, "商品"),
                                       (0.46, "用户"), (0.29, "长连接")]):
        mid_x = 0.762 + idx * 0.004
        ax.plot([src_x, mid_x], [src_y, src_y], color=C_GREEN, lw=1.5, zorder=2,
                solid_capstyle="round")
        ax.plot([mid_x, mid_x], [src_y, ty], color=C_GREEN, lw=1.5, zorder=2)
        ax.add_patch(FancyArrowPatch((mid_x, ty), (0.80, ty), arrowstyle="-|>",
                                     mutation_scale=12, linewidth=1.5,
                                     color=C_GREEN, zorder=2))
    ax.text(0.745, 0.555, "转发", fontsize=8.5, color=C_GREEN, rotation=90,
            ha="center", va="center")

    # 返回箭头
    ax.add_patch(FancyArrowPatch((0.80, 0.235), (0.716, 0.245), arrowstyle="-|>",
                                 mutation_scale=12, linewidth=1.5,
                                 color=C_PURPLE, zorder=2,
                                 connectionstyle="arc3,rad=0.2"))
    ax.text(0.762, 0.208, "响应", fontsize=8.5, color=C_PURPLE, ha="center")

    # 底部说明
    ax.text(0.5, 0.015,
            "全链路基于 WebFlux + Reactor Netty，非阻塞事件驱动，单机可支撑数万 QPS",
            ha="center", va="center", fontsize=9.5, color=C_GRAY, style="italic")

    save(fig, "01-architecture.png")


# ============================================================
# 图 2：过滤器链的 pre/post 双阶段
# ============================================================
def fig2():
    fig, ax = new_ax(12.5, 7.0)
    ax.text(0.5, 0.955, "过滤器链：前置（pre）与后置（post）双阶段执行顺序",
            ha="center", va="center", fontsize=14.5, fontweight="bold", color=C_MAIN)

    # 前置阶段
    ax.add_patch(FancyBboxPatch((0.04, 0.50), 0.92, 0.36,
                                boxstyle="round,pad=0.006,rounding_size=0.014",
                                linewidth=1.8, edgecolor=C_MAIN, facecolor="#f7fbff", zorder=1))
    ax.text(0.5, 0.828, "前置阶段（pre）：按 order 升序执行", ha="center", va="center",
            fontsize=11.5, fontweight="bold", color=C_MAIN)

    items = [
        ("order=-100\nForwardRouting", 0.075, C_PURPLE_L, C_PURPLE),
        ("order=50\nAccessLog", 0.235, C_MAIN_L, C_MAIN),
        ("order=100\nAuth 鉴权", 0.395, C_ACCENT_L, C_ACCENT),
        ("order=10100\n路由级 Filter", 0.555, C_ACCENT_L, C_ACCENT),
        ("order=10150\nLoadBalancer", 0.715, C_PURPLE_L, C_PURPLE),
        ("order=MAX\nNettyRouting", 0.865, C_GREEN_L, C_GREEN),
    ]
    for label, x, fc, ec in items:
        box(ax, x, 0.585, 0.115, 0.145, label, fc, ec, fs=8.5)
    for i in range(len(items) - 1):
        x1 = items[i][1] + 0.115
        x2 = items[i + 1][1]
        arrow(ax, (x1, 0.6575), (x2, 0.6575), "", lw=1.4)

    # 转发点
    box(ax, 0.40, 0.435, 0.20, 0.055, "转发到下游服务", C_GREEN_L, C_GREEN, fs=9.5, bold=True)

    # 后置阶段
    ax.add_patch(FancyBboxPatch((0.04, 0.10), 0.92, 0.29,
                                boxstyle="round,pad=0.006,rounding_size=0.014",
                                linewidth=1.8, edgecolor=C_ACCENT, facecolor="#fffaf6", zorder=1))
    ax.text(0.5, 0.355, "后置阶段（post）：按 order 逆序执行", ha="center", va="center",
            fontsize=11.5, fontweight="bold", color=C_ACCENT)

    post = [
        ("NettyRouting", 0.865, C_GREEN_L, C_GREEN),
        ("LoadBalancer", 0.715, C_PURPLE_L, C_PURPLE),
        ("路由级 Filter", 0.555, C_ACCENT_L, C_ACCENT),
        ("Auth 鉴权", 0.395, C_ACCENT_L, C_ACCENT),
        ("AccessLog", 0.235, C_MAIN_L, C_MAIN),
        ("ForwardRouting", 0.075, C_PURPLE_L, C_PURPLE),
    ]
    for label, x, fc, ec in post:
        box(ax, x, 0.175, 0.115, 0.115, label, fc, ec, fs=8.5)
    for i in range(len(post) - 1):
        x1 = post[i][1]
        x2 = post[i + 1][1] + 0.115
        arrow(ax, (x1, 0.2325), (x2, 0.2325), "", lw=1.4, color=C_ACCENT)

    # 连接线
    arrow(ax, (0.50, 0.50), (0.50, 0.435), "")
    arrow(ax, (0.50, 0.435), (0.50, 0.39), "")

    ax.text(0.5, 0.045,
            "关键：后置阶段顺序与前置阶段相反 —— order=10 的过滤器若在 order=5 之后进入，其后置逻辑反而先执行",
            ha="center", va="center", fontsize=9.5, color=C_ACCENT, style="italic")

    save(fig, "02-filter-chain.png")


# ============================================================
# 图 3：路由匹配流程
# ============================================================
def fig3():
    fig, ax = new_ax(11.5, 7.2)
    ax.text(0.5, 0.955, "路由匹配与转发的完整决策流程",
            ha="center", va="center", fontsize=14.5, fontweight="bold", color=C_MAIN)

    # 请求进入
    box(ax, 0.32, 0.84, 0.36, 0.085, "请求进入 Gateway", C_GRAY_L, C_BORDER, fs=10.5, bold=True)

    # 步骤
    steps = [
        ("步骤 1  路由缓存查找\nCachingRouteLocator.getRoutes()\n按 order 升序排列", C_MAIN_L, C_MAIN),
        ("步骤 2  断言匹配\nRoutePredicateHandlerMapping\n逐条匹配 Path/Method/Header…", C_MAIN_L, C_MAIN),
        ("步骤 3  构建过滤器链\nFilteringWebHandler\n合并 GlobalFilter 与路由级 Filter", C_ACCENT_L, C_ACCENT),
        ("步骤 4  路由地址改写\nRouteToRequestUrlFilter\n写入 GATEWAY_REQUEST_URL_ATTR", C_PURPLE_L, C_PURPLE),
        ("步骤 5  执行过滤器链\npre 阶段 → 转发 → post 阶段", C_ACCENT_L, C_ACCENT),
        ("步骤 6  发起转发\nNettyRoutingFilter\nReactor Netty HttpClient", C_GREEN_L, C_GREEN),
    ]
    y = 0.725
    for text, fc, ec in steps:
        box(ax, 0.21, y, 0.58, 0.105, text, fc, ec, fs=8.8)
        y -= 0.115
        if y > 0.12:
            arrow(ax, (0.50, y + 0.115), (0.50, y), "", lw=1.5)

    # 分支：匹配失败
    box(ax, 0.835, 0.60, 0.155, 0.105, "匹配失败\n404 Not Found", "#fdecea", "#c0392b", fs=9)
    arrow(ax, (0.79, 0.715), (0.835, 0.678), "无路由命中", color="#c0392b", fs=8.5)

    # 分支：转发
    box(ax, 0.835, 0.30, 0.155, 0.105, "转发到下游\n200 OK", C_GREEN_L, C_GREEN, fs=9)
    arrow(ax, (0.79, 0.315), (0.835, 0.335), "转发成功", color=C_GREEN, fs=8.5)

    # 旁注
    ax.add_patch(FancyBboxPatch((0.015, 0.16), 0.175, 0.52,
                                boxstyle="round,pad=0.006,rounding_size=0.012",
                                linewidth=1.4, edgecolor=C_GRAY, facecolor=C_GRAY_L, zorder=1))
    ax.text(0.1025, 0.645, "关键机制", ha="center", fontsize=10.5,
            fontweight="bold", color=C_MAIN)
    ax.text(0.1025, 0.375,
            "• 路由缓存\n  CachingRouteLocator\n  由 RefreshRoutesEvent 刷新\n\n"
            "• 断言短路\n  多条谓词按 AND 组合\n  任一不满足则试下一条路由\n\n"
            "• order 决定优先级\n  数值越小越先匹配",
            ha="center", va="center", fontsize=7.8, color="#333333", linespacing=1.6)

    save(fig, "03-route-matching.png")


# ============================================================
# 图 4：熔断降级状态机
# ============================================================
def fig4():
    fig, ax = new_ax(12, 6.6)
    ax.text(0.5, 0.95, "熔断器状态机与降级链路（Resilience4j）",
            ha="center", va="center", fontsize=14.5, fontweight="bold", color=C_MAIN)

    states = {
        "CLOSED\n（闭合，正常放行）": (0.075, 0.62, C_GREEN_L, C_GREEN),
        "OPEN\n（打开，直接降级）": (0.395, 0.62, "#fdecea", "#c0392b"),
        "HALF_OPEN\n（半开，试探放行）": (0.715, 0.62, C_ACCENT_L, C_ACCENT),
    }
    for label, (x, y, fc, ec) in states.items():
        box(ax, x, y, 0.21, 0.145, label, fc, ec, fs=10, bold=True)

    # CLOSED -> OPEN
    arrow(ax, (0.285, 0.6925), (0.395, 0.6925), "失败率 ≥ 阈值", color="#c0392b", fs=9)
    # OPEN -> HALF_OPEN
    arrow(ax, (0.605, 0.6925), (0.715, 0.6925), "等待 wait-duration", color=C_ACCENT, fs=9)
    # HALF_OPEN -> CLOSED
    arrow(ax, (0.82, 0.62), (0.30, 0.50), "试探成功", color=C_GREEN, fs=9, rad=0.16)
    # HALF_OPEN -> OPEN
    arrow(ax, (0.75, 0.62), (0.50, 0.50), "试探失败", color="#c0392b", fs=9, rad=-0.16)

    # 降级路径
    ax.add_patch(FancyBboxPatch((0.02, 0.10), 0.96, 0.27,
                                boxstyle="round,pad=0.006,rounding_size=0.012",
                                linewidth=1.6, edgecolor=C_ACCENT, facecolor="#fffaf6", zorder=1))
    ax.text(0.5, 0.335, "降级（fallback）链路", ha="center", fontsize=11,
            fontweight="bold", color=C_ACCENT)

    box(ax, 0.05, 0.145, 0.20, 0.13, "下游返回 5xx\n或连接超时", "#fdecea", "#c0392b", fs=9.2)
    box(ax, 0.30, 0.145, 0.22, 0.13, "CircuitBreaker 过滤器\n匹配 statusCodes\n判定为失败", C_ACCENT_L, C_ACCENT, fs=8.8)
    box(ax, 0.57, 0.145, 0.20, 0.13, "熔断器打开\n直接短路\n不再打下游", "#fdecea", "#c0392b", fs=9.2)
    box(ax, 0.82, 0.145, 0.15, 0.13, "forward:/fallback\n返回 503", C_MAIN_L, C_MAIN, fs=9.2)

    arrow(ax, (0.25, 0.21), (0.30, 0.21), "")
    arrow(ax, (0.52, 0.21), (0.57, 0.21), "")
    arrow(ax, (0.77, 0.21), (0.82, 0.21), "")

    ax.text(0.5, 0.045,
            "注意：5xx 响应默认不算失败，必须显式配置 statusCodes，否则只有异常/超时才计入失败率",
            ha="center", va="center", fontsize=9.5, color="#c0392b", style="italic")

    save(fig, "04-circuit-breaker.png")


# ============================================================
# 图 5：令牌桶限流原理
# ============================================================
def fig5():
    fig, ax = new_ax(12, 6.4)
    ax.text(0.5, 0.95, "令牌桶限流原理（RequestRateLimiter）",
            ha="center", va="center", fontsize=14.5, fontweight="bold", color=C_MAIN)

    # 令牌桶示意
    ax.add_patch(FancyBboxPatch((0.05, 0.36), 0.40, 0.44,
                                boxstyle="round,pad=0.006,rounding_size=0.014",
                                linewidth=2.0, edgecolor=C_MAIN, facecolor="#f7fbff", zorder=1))
    ax.text(0.25, 0.755, "令牌桶（每个限流键一个）", ha="center", fontsize=10.5,
            fontweight="bold", color=C_MAIN)

    # 桶里的令牌
    for i in range(7):
        x = 0.085 + (i % 4) * 0.088
        y = 0.60 - (i // 4) * 0.085
        c = Circle((x, y), 0.026, facecolor=C_MAIN, edgecolor="white", lw=1.2, zorder=3)
        ax.add_patch(c)
    for i in range(3):
        x = 0.085 + i * 0.088
        y = 0.43
        c = Circle((x, y), 0.026, facecolor="white", edgecolor=C_MAIN, lw=1.2,
                   linestyle="--", zorder=3)
        ax.add_patch(c)
    ax.text(0.25, 0.385, "（虚线为空桶位置）", ha="center", fontsize=8.5, color=C_GRAY)

    # 补充令牌
    arrow(ax, (0.25, 0.875), (0.25, 0.825), "每秒补充\nreplenish-rate 个", color=C_GREEN,
          fs=8.8, lofs=8.8)

    # 右侧说明
    ax.add_patch(FancyBboxPatch((0.50, 0.28), 0.47, 0.52,
                                boxstyle="round,pad=0.006,rounding_size=0.014",
                                linewidth=1.6, edgecolor=C_ACCENT, facecolor="#fffaf6", zorder=1))
    ax.text(0.735, 0.745, "三个核心参数", ha="center", fontsize=11,
            fontweight="bold", color=C_ACCENT)
    ax.text(0.735, 0.52,
            "replenish-rate     每秒补充的令牌数\n"
            "burst-capacity     桶容量上限（允许的突发量）\n"
            "requested-tokens   单次请求消耗的令牌数\n\n"
            "限流键由 KeyResolver 决定：\n"
            "     按用户 —— X-User-Id 请求头\n"
            "     按 IP  —— X-Forwarded-For / remoteAddress\n"
            "     按接口 —— 请求路径\n\n"
            "同一个键共享一个令牌桶，不同键互不影响",
            ha="center", va="center", fontsize=8.6, color="#333333", linespacing=1.6)

    # 请求流程
    box(ax, 0.05, 0.14, 0.20, 0.115, "请求到达\nKeyResolver 解析键", C_MAIN_L, C_MAIN, fs=9)
    box(ax, 0.285, 0.14, 0.165, 0.115, "尝试取\nrequested-tokens 个", C_ACCENT_L, C_ACCENT, fs=9)
    box(ax, 0.485, 0.185, 0.17, 0.075, "取到 → 放行", C_GREEN_L, C_GREEN, fs=9.2, bold=True)
    box(ax, 0.485, 0.095, 0.17, 0.075, "取不到 → 429", "#fdecea", "#c0392b", fs=9.2, bold=True)

    arrow(ax, (0.25, 0.1975), (0.285, 0.1975), "")
    arrow(ax, (0.385, 0.1975), (0.485, 0.2225), "成功", color=C_GREEN, fs=8.5, rad=-0.25)
    arrow(ax, (0.385, 0.1975), (0.485, 0.1325), "失败", color="#c0392b", fs=8.5, rad=0.25)

    save(fig, "05-rate-limit.png")


# ============================================================
# 图 6：对比图（Servlet vs WebFlux / SCG vs Nginx）
# ============================================================
def fig6():
    fig, ax = new_12 = new_ax(12, 6.6)
    ax.text(0.5, 0.95, "技术选型对比：Servlet 阻塞模型 vs WebFlux 响应式模型",
            ha="center", va="center", fontsize=14.5, fontweight="bold", color=C_MAIN)

    # 左：Servlet
    ax.add_patch(FancyBboxPatch((0.03, 0.08), 0.44, 0.78,
                                boxstyle="round,pad=0.006,rounding_size=0.014",
                                linewidth=1.8, edgecolor="#c0392b", facecolor="#fdf3f2", zorder=1))
    ax.text(0.25, 0.815, "Servlet 阻塞模型（Tomcat）", ha="center", fontsize=11,
            fontweight="bold", color="#c0392b")
    for i in range(4):
        box(ax, 0.075, 0.66 - i * 0.145, 0.35, 0.10,
            f"线程 T{i+1}  阻塞等待下游", "#fdecea", "#c0392b", fs=9)
    ax.text(0.25, 0.165,
            "线程数 ≈ 并发数\n下游慢 → 线程被占住 → 排队等待\n单机承载能力受线程数限制",
            ha="center", va="center", fontsize=8.5, color="#7b241c", linespacing=1.6)

    # 右：WebFlux
    ax.add_patch(FancyBboxPatch((0.53, 0.08), 0.44, 0.78,
                                boxstyle="round,pad=0.006,rounding_size=0.014",
                                linewidth=1.8, edgecolor=C_GREEN, facecolor="#f2f9f2", zorder=1))
    ax.text(0.75, 0.815, "WebFlux 响应式模型（Netty）", ha="center", fontsize=11,
            fontweight="bold", color=C_GREEN)
    box(ax, 0.575, 0.60, 0.35, 0.12, "Event Loop 线程（少量）\nreactor-http-epoll-N",
        C_GREEN_L, C_GREEN, fs=9)
    for i in range(3):
        box(ax, 0.575 + i * 0.125, 0.40, 0.105, 0.13,
            f"请求 A{i+1}", C_MAIN_L, C_MAIN, fs=8.5)
    ax.text(0.75, 0.325, "↓ 非阻塞挂起，线程被释放去处理其他请求",
            ha="center", fontsize=8.8, color=C_GREEN)
    box(ax, 0.575, 0.155, 0.35, 0.115, "少量线程即可承载海量并发\nI/O 等待不占用线程",
        C_GREEN_L, C_GREEN, fs=9)
    ax.text(0.75, 0.145, "适合网关这种 I/O 密集型场景",
            ha="center", va="center", fontsize=8.5, color="#1e5631", style="italic")

    # 中间对比
    ax.text(0.5, 0.50, "VS", ha="center", va="center", fontsize=15,
            fontweight="bold", color=C_MAIN,
            bbox=dict(boxstyle="circle,pad=0.42", fc="white", ec=C_MAIN, lw=1.8))

    save(fig, "06-reactive-comparison.png")


if __name__ == "__main__":
    fig1()
    fig2()
    fig3()
    fig4()
    fig5()
    fig6()
    print("ALL DONE")
