package com.kunzz.inventory.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kunzz.inventory.common.BusinessException;
import com.kunzz.inventory.entity.User;
import com.kunzz.inventory.entity.UserSidebarPermission;
import com.kunzz.inventory.mapper.StaffMapper;
import com.kunzz.inventory.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进出货删除 PIN（2026-12-11，任务 2026-12-11-delete-pin）
 *
 * <ul>
 *   <li>PIN 是全公司共用的 4 位数字，只存 BCrypt 摘要（system_settings.stock_delete_pin）。</li>
 *   <li>谁能设置/修改：能进人事管理页面的人（侧边栏 hr 组），与 PagePermissionInterceptor 同一口径：
 *       special（老板）、从未配置过侧边栏权限的账号也放行。每次设置都要输入自己的登录密码确认。</li>
 *   <li>谁能删除：库存权限 views 里勾了 delete（「删除人」）的账号。没配置过库存权限的老账号<b>不</b>放行。</li>
 *   <li>输错：每人单独计次（stock_delete_pin_fails）。连续 3 次 → 自动取消此人的「删除人」勾选并清零，
 *       由人事部在权限设定里重新勾回。输对一次清零。</li>
 *   <li>验证通过后发一个短时删除令牌（内存，3 分钟，只认本人），删除接口凭令牌放行；
 *       批量删除在有效期内复用同一个令牌，只需输一次 PIN。重启后令牌失效，重新输 PIN 即可。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StockDeletePinService {

    public static final int MAX_FAILS = 3;
    private static final String PIN_KEY = "stock_delete_pin";
    private static final long TOKEN_TTL_MS = 3 * 60 * 1000L;

    private final JdbcTemplate jdbc;
    private final PasswordEncoder passwordEncoder;
    private final Argon2PasswordEncoder argon2PasswordEncoder;
    private final StaffMapper staffMapper;
    private final StaffService staffService;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;

    private final SecureRandom random = new SecureRandom();
    private record Grant(Integer userId, long expiresAtMs) { }
    private final Map<String, Grant> grants = new ConcurrentHashMap<>();

    // ---------- 状态 / 设置 ----------

    public Map<String, Object> status(User viewer) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> row = readPinRow();
        out.put("pinSet", row != null && row.get("setting_value") != null);
        out.put("updatedBy", row == null ? null : row.get("updated_by"));
        out.put("updatedAtMs", row == null ? null : row.get("updated_at_ms"));
        out.put("canManage", canManage(viewer));
        return out;
    }

    /** 设置 / 修改 PIN：需能进人事管理页面，并输入自己的登录密码确认 */
    public void setPin(User operator, String pin, String loginPassword) {
        if (!canManage(operator)) {
            throw new BusinessException(403, "只有能进人事管理页面的人才能设置删除 PIN");
        }
        if (pin == null || !pin.matches("\\d{4}")) {
            throw new BusinessException(400, "PIN 必须是 4 位数字");
        }
        User fresh = userRepository.findById(operator.getId())
                .orElseThrow(() -> new BusinessException(401, "账号不存在"));
        String pwd = loginPassword == null ? "" : loginPassword;
        boolean ok = passwordEncoder.matches(pwd, fresh.getPassword())
                || argon2PasswordEncoder.matches(pwd, fresh.getPassword());
        if (!ok) throw new BusinessException(400, "登录密码不正确");

        try {
            jdbc.update("INSERT INTO system_settings (setting_key, setting_value, updated_by, updated_at_ms) VALUES (?,?,?,?) "
                            + "ON DUPLICATE KEY UPDATE setting_value = VALUES(setting_value), updated_by = VALUES(updated_by), updated_at_ms = VALUES(updated_at_ms)",
                    PIN_KEY, passwordEncoder.encode(pin), operator.getDisplayName(), System.currentTimeMillis());
            // 换了 PIN：所有人的错误次数清零，旧令牌作废
            jdbc.update("DELETE FROM stock_delete_pin_fails");
        } catch (DataAccessException e) {
            log.error("[DeletePin] 保存失败（是否未执行 add_stock_delete_pin_20261211.sql？）", e);
            throw new BusinessException(500, "保存失败：数据库缺少 PIN 表，请先执行 add_stock_delete_pin_20261211.sql");
        }
        grants.clear();
        log.info("[DeletePin] PIN 已由 {}（id={}）设置/修改", operator.getDisplayName(), operator.getId());
    }

    /** 能进人事管理页面 = 侧边栏有 hr 组（special / 从未配置侧边栏权限 → 放行，同 PagePermissionInterceptor） */
    public boolean canManage(User u) {
        if (u == null) return false;
        if ("special".equalsIgnoreCase(String.valueOf(u.getAccountType()))) return true;
        UserSidebarPermission p = staffMapper.findSidebarPerm(u.getId());
        if (p == null || p.getPermissionsJson() == null || p.getPermissionsJson().isBlank()) return true;
        try {
            List<?> sections = objectMapper.readValue(p.getPermissionsJson(), List.class);
            return sections.stream().anyMatch(s -> "hr".equals(String.valueOf(s)));
        } catch (Exception e) {
            return false;
        }
    }

    /** 库存权限里勾了「删除人」（未配置过库存权限的老账号不放行） */
    public boolean canDelete(User u) {
        if (u == null) return false;
        Map<String, Object> perms = staffService.stockPerms(u.getId());
        return Boolean.TRUE.equals(perms.get("configured")) && Boolean.TRUE.equals(perms.get("canDelete"));
    }

    // ---------- 验证 PIN ----------

    /**
     * 验证 PIN，成功返回删除令牌。故意不加 @Transactional：输错要累计次数，抛异常时不能回滚。
     */
    public Map<String, Object> verify(User u, String pin) {
        if (!canDelete(u)) {
            throw new BusinessException(403, "你没有删除权限，请联系人事部在「权限设定 → 库存」勾选「删除人」");
        }
        Map<String, Object> row = readPinRow();
        String hash = row == null ? null : (String) row.get("setting_value");
        if (hash == null) {
            throw new BusinessException(400, "尚未设置删除 PIN，请联系人事部在人事管理页面设置");
        }
        if (pin != null && pin.matches("\\d{4}") && passwordEncoder.matches(pin, hash)) {
            jdbc.update("DELETE FROM stock_delete_pin_fails WHERE user_id = ?", u.getId());
            pruneGrants();
            byte[] raw = new byte[24];
            random.nextBytes(raw);
            String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
            grants.put(token, new Grant(u.getId(), System.currentTimeMillis() + TOKEN_TTL_MS));
            return Map.of("token", token, "expiresInSec", TOKEN_TTL_MS / 1000);
        }

        long now = System.currentTimeMillis();
        jdbc.update("INSERT INTO stock_delete_pin_fails (user_id, fail_count, last_fail_at_ms) VALUES (?,1,?) "
                + "ON DUPLICATE KEY UPDATE fail_count = fail_count + 1, last_fail_at_ms = VALUES(last_fail_at_ms)", u.getId(), now);
        Integer fails = jdbc.queryForObject("SELECT fail_count FROM stock_delete_pin_fails WHERE user_id = ?", Integer.class, u.getId());
        int n = fails == null ? 1 : fails;
        if (n >= MAX_FAILS) {
            revokeDeletePermission(u.getId());
            jdbc.update("DELETE FROM stock_delete_pin_fails WHERE user_id = ?", u.getId());
            grants.values().removeIf(g -> g.userId().equals(u.getId()));
            log.warn("[DeletePin] {}（id={}）连续输错 {} 次，已取消删除权限", u.getDisplayName(), u.getId(), n);
            throw new BusinessException(403, "PIN 连续输错 " + MAX_FAILS + " 次，你的删除权限已被取消。请联系人事部重新开通");
        }
        throw new BusinessException(400, "PIN 错误，还剩 " + (MAX_FAILS - n) + " 次机会");
    }

    /** 删除接口调用：令牌必须存在、未过期、属于本人，且此人仍有删除权限 */
    public void requireGrant(User u, String token) {
        if (u == null) throw new BusinessException(401, "未登录");
        Grant g = token == null ? null : grants.get(token);
        if (g == null || !g.userId().equals(u.getId()) || g.expiresAtMs() < System.currentTimeMillis()) {
            throw new BusinessException(403, "删除需要先输入 PIN（或 PIN 验证已过期，请重新输入）");
        }
        if (!canDelete(u)) {
            throw new BusinessException(403, "你没有删除权限，请联系人事部在「权限设定 → 库存」勾选「删除人」");
        }
    }

    // ---------- 内部 ----------

    private Map<String, Object> readPinRow() {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT setting_value, updated_by, updated_at_ms FROM system_settings WHERE setting_key = ?", PIN_KEY);
            return rows.isEmpty() ? null : rows.get(0);
        } catch (DataAccessException e) {
            log.warn("[DeletePin] 读取 system_settings 失败（是否未执行 add_stock_delete_pin_20261211.sql？）: {}", e.getMessage());
            return null;
        }
    }

    private void pruneGrants() {
        long now = System.currentTimeMillis();
        grants.values().removeIf(g -> g.expiresAtMs() < now);
    }

    /** 从库存权限 views 里拿掉 delete（user_page_permissions 与 user_sidebar_permissions.page_permissions_json 两处同步） */
    @SuppressWarnings("unchecked")
    public void revokeDeletePermission(Integer userId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, permissions_json FROM user_page_permissions WHERE user_id = ? AND page_key = 'stock_inventory'", userId);
        for (Map<String, Object> r : rows) {
            try {
                Map<String, Object> json = objectMapper.readValue(String.valueOf(r.get("permissions_json")), Map.class);
                if (removeDeleteView(json)) {
                    jdbc.update("UPDATE user_page_permissions SET permissions_json = ? WHERE id = ?",
                            objectMapper.writeValueAsString(json), r.get("id"));
                }
            } catch (Exception e) {
                log.error("[DeletePin] 取消 user_page_permissions 删除权限失败 userId={}", userId, e);
            }
        }
        UserSidebarPermission p = staffMapper.findSidebarPerm(userId);
        if (p != null && p.getPagePermissionsJson() != null && !p.getPagePermissionsJson().isBlank()) {
            try {
                Map<String, Object> pages = objectMapper.readValue(p.getPagePermissionsJson(), Map.class);
                if (pages.get("stock_inventory") instanceof Map<?, ?> stock
                        && removeDeleteView((Map<String, Object>) stock)) {
                    p.setPagePermissionsJson(objectMapper.writeValueAsString(pages));
                    staffMapper.upsertSidebarPerm(p);
                }
            } catch (Exception e) {
                log.error("[DeletePin] 取消 page_permissions_json 删除权限失败 userId={}", userId, e);
            }
        }
    }

    private boolean removeDeleteView(Map<String, Object> json) {
        if (json.get("views") instanceof List<?> views && views.contains("delete")) {
            List<Object> copy = new ArrayList<>(views);
            copy.removeIf("delete"::equals);
            json.put("views", copy);
            return true;
        }
        return false;
    }
}
