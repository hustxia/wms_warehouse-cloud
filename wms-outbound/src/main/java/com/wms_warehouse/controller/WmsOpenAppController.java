package com.wms_warehouse.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.log.Log;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.entity.WmsOpenApp;
import com.wms_warehouse.entity.WmsOpenCallbackTask;
import com.wms_warehouse.entity.WmsOpenOrderMap;
import com.wms_warehouse.mapper.WmsOpenAppMapper;
import com.wms_warehouse.mapper.WmsOpenCallbackTaskMapper;
import com.wms_warehouse.mapper.WmsOpenOrderMapMapper;
import com.wms_warehouse.service.OpenCallbackService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.3 F-01/F-02 开放接口配置（PC 端，登录 + 权限点）。
 *
 * <p>{@code appSecret} 一经保存不再明文返回，只能重置；页面拿到的是 {@code ******}。
 * 这不是「防内部人」而是「防截图外传」——密钥一旦进了截图就等于公开。
 */
@RestController
public class WmsOpenAppController {

    private static final String MASK = "******";
    private static final SecureRandom RANDOM = new SecureRandom();

    @Autowired
    private WmsOpenAppMapper appMapper;

    @Autowired
    private WmsOpenOrderMapMapper mapMapper;

    @Autowired
    private WmsOpenCallbackTaskMapper taskMapper;

    @Autowired
    private OpenCallbackService callbackService;

    @PostMapping("/wms_open_app/page")
    public Result<Map<String, Object>> page(@RequestBody Map<String, Object> body) {
        int pageNum = intOf(body.get("pageNum"), 1);
        int pageSize = intOf(body.get("pageSize"), 10);
        Page<WmsOpenApp> page = appMapper.selectPage(new Page<>(pageNum, pageSize),
                new LambdaQueryWrapper<WmsOpenApp>()
                        .like(StringUtils.hasText(str(body.get("appCode"))), WmsOpenApp::getAppCode, str(body.get("appCode")))
                        .eq(body.get("status") != null, WmsOpenApp::getStatus, intOf(body.get("status"), 1))
                        .orderByAsc(WmsOpenApp::getAppCode));
        page.getRecords().forEach(a -> a.setAppSecret(MASK));
        return Result.ok(pageResult(page.getRecords(), page.getTotal()));
    }

    @GetMapping("/wms_open_app/options")
    public Result<List<WmsOpenApp>> options() {
        List<WmsOpenApp> list = appMapper.selectList(new LambdaQueryWrapper<WmsOpenApp>()
                .eq(WmsOpenApp::getStatus, 1).orderByAsc(WmsOpenApp::getAppCode));
        list.forEach(a -> a.setAppSecret(MASK));
        return Result.ok(list);
    }

    @GetMapping("/wms_open_app/{id}")
    public Result<WmsOpenApp> detail(@PathVariable("id") Long id) {
        WmsOpenApp app = appMapper.selectById(id);
        if (app == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "应用不存在");
        }
        app.setAppSecret(MASK);
        return Result.ok(app);
    }

    @Log(title = "开放接口应用", type = "INSERT")
    @PostMapping("/wms_open_app")
    public Result<Map<String, Object>> create(@RequestBody WmsOpenApp body) {
        normalize(body, true);
        appMapper.insert(body);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(body.getId()));
        out.put("appCode", body.getAppCode());
        return Result.ok(out);
    }

    @Log(title = "开放接口应用", type = "UPDATE")
    @PutMapping("/wms_open_app")
    public Result<Map<String, Object>> update(@RequestBody WmsOpenApp body) {
        if (body.getId() == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "id 不能为空");
        }
        WmsOpenApp existing = appMapper.selectById(body.getId());
        if (existing == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "应用不存在");
        }
        normalize(body, false);
        if (!StringUtils.hasText(body.getAppSecret()) || MASK.equals(body.getAppSecret())) {
            body.setAppSecret(existing.getAppSecret());
        }
        appMapper.updateById(body);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(body.getId()));
        return Result.ok(out);
    }

    @Log(title = "开放接口应用", type = "DELETE")
    @DeleteMapping("/wms_open_app/{id}")
    public Result<Map<String, Object>> delete(@PathVariable("id") Long id) {
        appMapper.deleteById(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        return Result.ok(out);
    }

    @Log(title = "开放接口应用-重置密钥", type = "UPDATE")
    @PostMapping("/wms_open_app/{id}/reset-secret")
    public Result<Map<String, Object>> resetSecret(@PathVariable("id") Long id) {
        WmsOpenApp app = appMapper.selectById(id);
        if (app == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "应用不存在");
        }
        String secret = "sk-" + randomHex(24);
        WmsOpenApp patch = new WmsOpenApp();
        patch.setId(id);
        patch.setAppSecret(secret);
        appMapper.updateById(patch);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        out.put("appSecret", secret);
        return Result.ok(out);
    }

    @PostMapping("/wms_open_app/callback/page")
    public Result<Map<String, Object>> callbackPage(@RequestBody Map<String, Object> body) {
        Page<WmsOpenCallbackTask> page = taskMapper.selectPage(
                new Page<>(intOf(body.get("pageNum"), 1), intOf(body.get("pageSize"), 10)),
                new LambdaQueryWrapper<WmsOpenCallbackTask>()
                        .eq(StringUtils.hasText(str(body.get("appCode"))), WmsOpenCallbackTask::getAppCode, str(body.get("appCode")))
                        .eq(StringUtils.hasText(str(body.get("status"))), WmsOpenCallbackTask::getStatus, str(body.get("status")))
                        .orderByDesc(WmsOpenCallbackTask::getId));
        return Result.ok(pageResult(page.getRecords(), page.getTotal()));
    }

    @Log(title = "回传任务重投", type = "OTHER")
    @PostMapping("/wms_open_app/callback/retry/{id}")
    public Result<Map<String, Object>> retryCallback(@PathVariable("id") Long id) {
        return Result.ok(callbackService.retry(id));
    }

    @PostMapping("/wms_open_app/map/page")
    public Result<Map<String, Object>> mapPage(@RequestBody Map<String, Object> body) {
        Page<WmsOpenOrderMap> page = mapMapper.selectPage(
                new Page<>(intOf(body.get("pageNum"), 1), intOf(body.get("pageSize"), 10)),
                new LambdaQueryWrapper<WmsOpenOrderMap>()
                        .eq(StringUtils.hasText(str(body.get("appCode"))), WmsOpenOrderMap::getAppCode, str(body.get("appCode")))
                        .like(StringUtils.hasText(str(body.get("extOrderNo"))), WmsOpenOrderMap::getExtOrderNo, str(body.get("extOrderNo")))
                        .orderByDesc(WmsOpenOrderMap::getId));
        return Result.ok(pageResult(page.getRecords(), page.getTotal()));
    }

    private void normalize(WmsOpenApp body, boolean create) {
        if (!StringUtils.hasText(body.getAppCode())) {
            throw new BusinessException(BizCode.BIZ_FAIL, "appCode 不能为空");
        }
        if (!StringUtils.hasText(body.getAppName())) {
            throw new BusinessException(BizCode.BIZ_FAIL, "appName 不能为空");
        }
        if (body.getAppType() == null || body.getAppType().isBlank()) {
            body.setAppType("ERP");
        }
        if (body.getCallbackMode() == null || body.getCallbackMode().isBlank()) {
            body.setCallbackMode("PULL");
        }
        if (body.getStatus() == null) {
            body.setStatus(1);
        }
        if (create) {
            if (!StringUtils.hasText(body.getAppKey())) {
                body.setAppKey("ak-" + randomHex(12));
            }
            if (!StringUtils.hasText(body.getAppSecret()) || MASK.equals(body.getAppSecret())) {
                body.setAppSecret("sk-" + randomHex(24));
            }
        }
    }

    private Map<String, Object> pageResult(List<?> rows, long total) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", rows);
        out.put("total", total);
        return out;
    }

    private static String randomHex(int bytes) {
        byte[] buf = new byte[bytes];
        RANDOM.nextBytes(buf);
        return HexFormat.of().formatHex(buf);
    }

    private static int intOf(Object o, int def) {
        if (o == null) {
            return def;
        }
        try {
            return Integer.parseInt(String.valueOf(o));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
