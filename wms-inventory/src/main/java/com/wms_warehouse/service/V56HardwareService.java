package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.wms_warehouse.service.V56Support.*;

/**
 * V5.6 模拟硬件作业适配层（M12-12 语音 / M12-13 PTL / M15-8 RFID / M15-10 称重 / M4-17 播种）。
 *
 * <p>全部为独立适配层 + 模拟采集与协议日志；不做真实硬件驱动，不写库存数量；
 * 写端点统一 requestId 幂等且先判回放再做状态校验。
 */
@Service
public class V56HardwareService {

    @Autowired
    private V56Support s;

    // ==================== M12-12 语音拣货 ====================

    public Map<String, Object> voiceCreate(Map<String, Object> b) {
        Long deviceId = lng(b, "deviceId");
        String pickTaskNo = str(b, "pickTaskNo");
        Long warehouseId = lng(b, "warehouseId");
        Map<String, Object> dev = s.requireDevice(deviceId, "VOICE", true);
        if (!StringUtils.hasText(pickTaskNo)) throw new BusinessException(BizCode.BIZ_FAIL, "pickTaskNo 必填");
        if (warehouseId == null) warehouseId = toLong(dev.get("warehouseId"));
        s.requireWarehouseScope(warehouseId);
        List<?> rawSteps = b.get("steps") instanceof List<?> l ? l : List.of();
        List<Map<String, Object>> steps = new ArrayList<>();
        if (rawSteps.isEmpty()) {
            steps.add(step(1, "请前往 A-01-01 库位，拣取 6 件，复诵库位码", "A-01-01", new BigDecimal("6")));
            steps.add(step(2, "请前往 A-01-02 库位，拣取 4 件，复诵库位码", "A-01-02", new BigDecimal("4")));
        } else {
            int no = 1;
            for (Object o : rawSteps) {
                if (!(o instanceof Map<?, ?> mm)) throw new BusinessException(BizCode.BIZ_FAIL, "steps 明细格式错误");
                Map<String, Object> m = new LinkedHashMap<>();
                mm.forEach((k, v) -> m.put(String.valueOf(k), v));
                String code = str(m, "expectedCode");
                BigDecimal qty = dec(m, "qty");
                if (!StringUtils.hasText(code)) throw new BusinessException(BizCode.BIZ_FAIL, "steps 需 expectedCode");
                requirePositive(qty, "steps.qty");
                String instruction = str(m, "instruction");
                if (!StringUtils.hasText(instruction)) {
                    instruction = "请前往 " + code + " 库位，拣取 " + plain(qty) + " 件，复诵库位码";
                }
                steps.add(step(no++, instruction, code, qty));
            }
        }
        final Long fWh = warehouseId;
        final String fDevCode = str(dev, "deviceCode");
        final String fDevId = String.valueOf(deviceId);
        return s.idempotent(str(b, "requestId"), "V56_VOICE_CREATE", () -> {
            long id = IdWorker.getId();
            String sessionNo = nextNo("VP");
            s.jdbcTemplate.update("""
                    INSERT INTO wms_voice_pick_session
                      (id, session_no, pick_task_no, device_id, warehouse_id, status, step_no,
                       total_steps, confirmed_qty, simulated, remark, request_id,
                       create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, 'CREATED', 0, ?, 0, 1, ?, ?, ?, NOW(), ?, NOW(), 0)
                    """, id, sessionNo, pickTaskNo, deviceId, fWh, steps.size(),
                    str(b, "remark"), str(b, "requestId"), operator(), operator());
            for (Map<String, Object> st : steps) {
                s.jdbcTemplate.update("""
                        INSERT INTO wms_voice_pick_step
                          (id, session_no, step_no, instruction, expected_code, qty, status,
                           create_by, create_time, update_by, update_time, deleted)
                        VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?, NOW(), ?, NOW(), 0)
                        """, IdWorker.getId(), sessionNo, st.get("stepNo"), st.get("instruction"),
                        st.get("expectedCode"), st.get("qty"), operator(), operator());
            }
            s.recordUsage(deviceId, fDevCode, "VOICE", sessionNo, pickTaskNo, 60);
            return Map.of("id", String.valueOf(id), "sessionNo", sessionNo, "status", "CREATED",
                    "totalSteps", steps.size(), "instructions", steps);
        });
    }

    public Map<String, Object> voiceConfirm(Map<String, Object> b) {
        String sessionNo = str(b, "sessionNo");
        Integer stepNo = intOf(b, "stepNo", 0);
        String spokenCode = str(b, "spokenCode");
        if (!StringUtils.hasText(sessionNo) || stepNo <= 0 || !StringUtils.hasText(spokenCode)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "sessionNo/stepNo/spokenCode 必填");
        }
        Map<String, Object> session = requireVoiceSession(sessionNo);
        s.requireWarehouseScope(toLong(session.get("warehouseId")));
        if (!"CREATED".equals(str(session, "status")) && !"IN_PROGRESS".equals(str(session, "status"))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "语音会话状态不允许确认：" + str(session, "status"));
        }
        Map<String, Object> step = s.one("""
                SELECT * FROM wms_voice_pick_step
                WHERE session_no = ? AND step_no = ? AND status = 'PENDING' AND deleted = 0
                """, sessionNo, stepNo);
        if (step == null) throw new BusinessException(BizCode.FIELD_READONLY, "语音指令不存在或已确认");
        if (!spokenCode.trim().equalsIgnoreCase(str(step, "expectedCode"))) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "复诵码不匹配：期望 " + str(step, "expectedCode") + "，实际 " + spokenCode);
        }
        return s.idempotent(str(b, "requestId"), "V56_VOICE_CONFIRM", () -> {
            s.jdbcTemplate.update("""
                    UPDATE wms_voice_pick_step
                    SET spoken_code = ?, status = 'CONFIRMED', confirmed_at = NOW(),
                        update_by = ?, update_time = NOW()
                    WHERE id = ? AND status = 'PENDING' AND deleted = 0
                    """, spokenCode.trim(), operator(), step.get("id"));
            BigDecimal qty = step.get("qty") == null ? BigDecimal.ZERO : new BigDecimal(String.valueOf(step.get("qty")));
            int pending = s.count("""
                    SELECT COUNT(*) FROM wms_voice_pick_step
                    WHERE session_no = ? AND status = 'PENDING' AND deleted = 0
                    """, sessionNo);
            String nextStatus = pending == 0 ? "DONE" : "IN_PROGRESS";
            s.jdbcTemplate.update("""
                    UPDATE wms_voice_pick_session
                    SET status = ?, step_no = ?, confirmed_qty = confirmed_qty + ?,
                        update_by = ?, update_time = NOW()
                    WHERE id = ? AND status IN ('CREATED','IN_PROGRESS') AND deleted = 0
                    """, nextStatus, stepNo, qty, operator(), session.get("id"));
            if ("DONE".equals(nextStatus)) {
                Map<String, Object> dev = s.requireDevice(toLong(session.get("deviceId")), "VOICE", false);
                s.recordUsage(toLong(session.get("deviceId")), str(dev, "deviceCode"),
                        "VOICE", sessionNo, str(session, "pickTaskNo"), 30);
            }
            return Map.of("sessionNo", sessionNo, "stepNo", stepNo, "status", nextStatus,
                    "confirmedQty", qty);
        });
    }

    public Map<String, Object> voiceComplete(Map<String, Object> b) {
        String sessionNo = str(b, "sessionNo");
        Map<String, Object> session = requireVoiceSession(sessionNo);
        s.requireWarehouseScope(toLong(session.get("warehouseId")));
        if (!"IN_PROGRESS".equals(str(session, "status")) && !"CREATED".equals(str(session, "status"))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "会话不可完工：" + str(session, "status"));
        }
        if (s.count("SELECT COUNT(*) FROM wms_voice_pick_step WHERE session_no = ? AND status = 'PENDING' AND deleted = 0",
                sessionNo) > 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "仍有未确认的语音指令，不可完工");
        }
        return s.idempotent(str(b, "requestId"), "V56_VOICE_COMPLETE", () -> {
            s.transition("wms_voice_pick_session", toLong(session.get("id")),
                    str(session, "status"), "DONE", null);
            return Map.of("sessionNo", sessionNo, "status", "DONE");
        });
    }

    public Map<String, Object> voiceCancel(Map<String, Object> b) {
        String sessionNo = str(b, "sessionNo");
        Map<String, Object> session = requireVoiceSession(sessionNo);
        s.requireWarehouseScope(toLong(session.get("warehouseId")));
        return s.idempotent(str(b, "requestId"), "V56_VOICE_CANCEL", () -> {
            s.transition("wms_voice_pick_session", toLong(session.get("id")),
                    str(session, "status"), "CANCELLED", "remark = ?", str(b, "reason"));
            return Map.of("sessionNo", sessionNo, "status", "CANCELLED");
        });
    }

    public Map<String, Object> voicePage(Map<String, Object> b) {
        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        s.appendScope(where, args, "warehouse_id", true);
        s.appendText(where, args, "session_no", str(b, "sessionNo"), true);
        s.appendText(where, args, "status", str(b, "status"), false);
        return s.queryPage("wms_voice_pick_session", where.toString(), args, "id DESC", b);
    }

    public Map<String, Object> voiceDetail(String sessionNo) {
        Map<String, Object> session = requireVoiceSession(sessionNo);
        s.requireWarehouseScope(toLong(session.get("warehouseId")));
        return Map.of("session", s.rows("SELECT * FROM wms_voice_pick_session WHERE id = ?", session.get("id")).get(0),
                "steps", s.rows("SELECT * FROM wms_voice_pick_step WHERE session_no = ? AND deleted = 0 ORDER BY step_no",
                        sessionNo));
    }

    private Map<String, Object> requireVoiceSession(String sessionNo) {
        if (!StringUtils.hasText(sessionNo)) throw new BusinessException(BizCode.BIZ_FAIL, "sessionNo 必填");
        Map<String, Object> session = s.one("SELECT * FROM wms_voice_pick_session WHERE session_no = ? AND deleted = 0", sessionNo);
        if (session == null) throw new BusinessException(BizCode.NOT_FOUND, "语音会话不存在：" + sessionNo);
        return session;
    }

    private static Map<String, Object> step(int no, String instruction, String code, BigDecimal qty) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("stepNo", no);
        m.put("instruction", instruction);
        m.put("expectedCode", code);
        m.put("qty", qty);
        return m;
    }

    // ==================== M12-13 电子标签 PTL ====================

    public Map<String, Object> ptlTagCreate(Map<String, Object> b) {
        String tagCode = str(b, "tagCode");
        Long deviceId = lng(b, "deviceId");
        Long warehouseId = lng(b, "warehouseId");
        Long locationId = lng(b, "locationId");
        if (!StringUtils.hasText(tagCode) || deviceId == null || locationId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "tagCode/deviceId/locationId 必填");
        }
        Map<String, Object> dev = s.requireDevice(deviceId, "PTL_CONTROLLER", false);
        if (warehouseId == null) warehouseId = toLong(dev.get("warehouseId"));
        s.requireWarehouseScope(warehouseId);
        s.requireLocationInWarehouse(locationId, warehouseId, "标签绑定库位");
        if (s.count("SELECT COUNT(*) FROM wms_ptl_tag WHERE tag_code = ? AND deleted = 0", tagCode) > 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "电子标签编码已存在：" + tagCode);
        }
        final Long fWh = warehouseId;
        return s.idempotent(str(b, "requestId"), "V56_PTL_TAG_CREATE", () -> {
            long id = IdWorker.getId();
            s.jdbcTemplate.update("""
                    INSERT INTO wms_ptl_tag
                      (id, tag_code, device_id, warehouse_id, location_id, status, pick_qty, confirmed_qty,
                       simulated, remark, request_id, create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, 'IDLE', 0, 0, 1, ?, ?, ?, NOW(), ?, NOW(), 0)
                    """, id, tagCode, deviceId, fWh, locationId, str(b, "remark"),
                    str(b, "requestId"), operator(), operator());
            return Map.of("id", String.valueOf(id), "tagCode", tagCode, "status", "IDLE");
        });
    }

    public Map<String, Object> ptlLight(Map<String, Object> b) {
        String tagCode = str(b, "tagCode");
        BigDecimal pickQty = dec(b, "pickQty");
        String taskNo = str(b, "taskNo");
        requirePositive(pickQty, "pickQty");
        Map<String, Object> tag = requireTag(tagCode);
        s.requireWarehouseScope(toLong(tag.get("warehouseId")));
        Map<String, Object> dev = s.requireDevice(toLong(tag.get("deviceId")), "PTL_CONTROLLER", true);
        if ("OFFLINE".equals(str(tag, "status"))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "电子标签掉线，不可点亮：" + tagCode);
        }
        final String fTask = taskNo == null ? nextNo("PTL") : taskNo;
        return s.idempotent(str(b, "requestId"), "V56_PTL_LIGHT", () -> {
            s.jdbcTemplate.update("""
                    UPDATE wms_ptl_tag SET status = 'LIT', pick_qty = ?, confirmed_qty = 0,
                       lit_at = NOW(), confirmed_at = NULL, update_by = ?, update_time = NOW()
                    WHERE id = ? AND status <> 'OFFLINE' AND deleted = 0
                    """, pickQty, operator(), tag.get("id"));
            appendSignal(tagCode, "LIGHT", "{\"qty\":" + plain(pickQty) + ",\"locationId\":\""
                    + tag.get("locationId") + "\"}", fTask, str(b, "requestId"));
            s.recordUsage(toLong(tag.get("deviceId")), str(dev, "deviceCode"), "PTL", fTask, tagCode, 10);
            return Map.of("tagCode", tagCode, "status", "LIT", "pickQty", pickQty, "taskNo", fTask);
        });
    }

    public Map<String, Object> ptlConfirm(Map<String, Object> b) {
        String tagCode = str(b, "tagCode");
        Map<String, Object> tag = requireTag(tagCode);
        s.requireWarehouseScope(toLong(tag.get("warehouseId")));
        if (!"LIT".equals(str(tag, "status"))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "标签非点亮状态，不可确认：" + str(tag, "status"));
        }
        BigDecimal pickQty = new BigDecimal(String.valueOf(tag.get("pickQty")));
        BigDecimal confirmedQty = dec(b, "confirmedQty");
        if (confirmedQty == null) confirmedQty = pickQty;
        if (confirmedQty.signum() <= 0 || confirmedQty.compareTo(pickQty) > 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "confirmedQty 必须大于 0 且不超过点亮数量 " + plain(pickQty));
        }
        final BigDecimal fQty = confirmedQty;
        return s.idempotent(str(b, "requestId"), "V56_PTL_CONFIRM", () -> {
            int n = s.jdbcTemplate.update("""
                    UPDATE wms_ptl_tag SET status = 'CONFIRMED', confirmed_qty = ?, confirmed_at = NOW(),
                       update_by = ?, update_time = NOW()
                    WHERE id = ? AND status = 'LIT' AND deleted = 0
                    """, fQty, operator(), tag.get("id"));
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "标签状态已被其他操作处理");
            appendSignal(tagCode, "CONFIRM", "{\"qty\":" + plain(fQty) + "}", str(b, "taskNo"), str(b, "requestId"));
            return Map.of("tagCode", tagCode, "status", "CONFIRMED", "confirmedQty", fQty);
        });
    }

    public Map<String, Object> ptlOff(Map<String, Object> b) {
        String tagCode = str(b, "tagCode");
        Map<String, Object> tag = requireTag(tagCode);
        s.requireWarehouseScope(toLong(tag.get("warehouseId")));
        if (!"LIT".equals(str(tag, "status")) && !"CONFIRMED".equals(str(tag, "status"))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "标签无需熄灭：" + str(tag, "status"));
        }
        return s.idempotent(str(b, "requestId"), "V56_PTL_OFF", () -> {
            s.transition("wms_ptl_tag", toLong(tag.get("id")), str(tag, "status"), "IDLE",
                    "pick_qty = 0, confirmed_qty = 0");
            appendSignal(tagCode, "OFF", "{}", str(b, "taskNo"), str(b, "requestId"));
            return Map.of("tagCode", tagCode, "status", "IDLE");
        });
    }

    public Map<String, Object> ptlTagPage(Map<String, Object> b) {
        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        s.appendScope(where, args, "warehouse_id", true);
        s.appendText(where, args, "tag_code", str(b, "tagCode"), true);
        s.appendText(where, args, "status", str(b, "status"), false);
        return s.queryPage("wms_ptl_tag", where.toString(), args, "id DESC", b);
    }

    public Map<String, Object> ptlSignalPage(Map<String, Object> b) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        s.appendText(where, args, "tag_code", str(b, "tagCode"), true);
        s.appendText(where, args, "signal_type", str(b, "signalType"), false);
        return s.queryAppendPage("wms_ptl_signal_log", where.toString(), args, "id DESC", b);
    }

    private Map<String, Object> requireTag(String tagCode) {
        if (!StringUtils.hasText(tagCode)) throw new BusinessException(BizCode.BIZ_FAIL, "tagCode 必填");
        Map<String, Object> tag = s.one("SELECT * FROM wms_ptl_tag WHERE tag_code = ? AND deleted = 0", tagCode);
        if (tag == null) throw new BusinessException(BizCode.NOT_FOUND, "电子标签不存在：" + tagCode);
        return tag;
    }

    private void appendSignal(String tagCode, String signalType, String payload, String taskNo, String requestId) {
        s.jdbcTemplate.update("""
                INSERT INTO wms_ptl_signal_log
                  (id, tag_code, signal_type, protocol, payload, task_no, request_id, operator, operated_at)
                VALUES (?, ?, ?, 'SIM-PTL-V1', ?, ?, ?, ?, NOW())
                """, IdWorker.getId(), tagCode, signalType, payload, taskNo, requestId, operator());
    }

    // ==================== M15-8 RFID 与 M15-10 称重 ====================

    public Map<String, Object> rfid(Map<String, Object> b, String action) {
        Long deviceId = lng(b, "deviceId");
        String epc = str(b, "epc");
        if (!StringUtils.hasText(epc)) throw new BusinessException(BizCode.BIZ_FAIL, "epc 必填");
        Map<String, Object> dev = s.requireDevice(deviceId, "RFID_READER", true);
        s.requireWarehouseScope(toLong(dev.get("warehouseId")));
        Long skuId = lng(b, "skuId");
        String batchNo = str(b, "batchNo");
        Long locationId = lng(b, "locationId");
        s.requireSku(skuId);
        s.requireLocationInWarehouse(locationId, toLong(dev.get("warehouseId")), "读写位置库位");
        int unknown = skuId == null ? 1 : 0;
        final Long fSku = skuId;
        final String fBatch = batchNo;
        final Long fLoc = locationId;
        final String fCode = str(dev, "deviceCode");
        final int fUnknown = unknown;
        return s.idempotent(str(b, "requestId"), "V56_RFID_" + action, () -> {
            s.jdbcTemplate.update("""
                    INSERT INTO wms_rfid_read_log
                      (id, device_id, reader_code, epc, sku_id, batch_no, location_id, action,
                       unknown_epc, simulated, request_id, operator, operated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, NOW())
                    """, IdWorker.getId(), deviceId, fCode, epc, fSku, fBatch, fLoc, action,
                    fUnknown, str(b, "requestId"), operator());
            s.recordUsage(deviceId, fCode, "RFID", str(b, "requestId"), epc, 5);
            return Map.of("deviceId", String.valueOf(deviceId), "epc", epc, "action", action,
                    "skuId", fSku == null ? "" : String.valueOf(fSku), "unknownEpc", fUnknown == 1);
        });
    }

    public Map<String, Object> rfidPage(Map<String, Object> b) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        s.appendText(where, args, "epc", str(b, "epc"), true);
        s.appendText(where, args, "action", str(b, "action"), false);
        return s.queryAppendPage("wms_rfid_read_log", where.toString(), args, "id DESC", b);
    }

    public Map<String, Object> scaleRead(Map<String, Object> b) {
        Long deviceId = lng(b, "deviceId");
        BigDecimal gross = dec(b, "grossWeight");
        BigDecimal tare = dec(b, "tareWeight");
        if (tare == null) tare = BigDecimal.ZERO;
        requirePositive(gross, "grossWeight");
        if (tare.signum() < 0) throw new BusinessException(BizCode.BIZ_FAIL, "tareWeight 不能为负");
        int stable = intOf(b, "stable", 1);
        if (stable == 0) throw new BusinessException(BizCode.FIELD_READONLY, "称重读数未稳定，禁止采信");
        BigDecimal net = gross.subtract(tare);
        if (net.signum() < 0) throw new BusinessException(BizCode.BIZ_FAIL, "净重不能为负（毛重小于皮重）");
        Map<String, Object> dev = s.requireDevice(deviceId, "SCALE", true);
        s.requireWarehouseScope(toLong(dev.get("warehouseId")));
        final BigDecimal fTare = tare;
        final BigDecimal fNet = net;
        final String fCode = str(dev, "deviceCode");
        return s.idempotent(str(b, "requestId"), "V56_SCALE_READ", () -> {
            long id = IdWorker.getId();
            s.jdbcTemplate.update("""
                    INSERT INTO wms_scale_reading_log
                      (id, device_id, scale_code, gross_weight, tare_weight, net_weight, unit,
                       stable, biz_no, simulated, request_id, operator, operated_at)
                    VALUES (?, ?, ?, ?, ?, ?, 'kg', 1, ?, 1, ?, ?, NOW())
                    """, id, deviceId, fCode, gross, fTare, fNet, str(b, "bizNo"),
                    str(b, "requestId"), operator());
            s.recordUsage(deviceId, fCode, "SCALE", str(b, "requestId"), str(b, "bizNo"), 5);
            return Map.of("id", String.valueOf(id), "deviceId", String.valueOf(deviceId),
                    "grossWeight", gross, "tareWeight", fTare, "netWeight", fNet, "stable", true);
        });
    }

    public Map<String, Object> scalePage(Map<String, Object> b) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        s.appendText(where, args, "scale_code", str(b, "scaleCode"), true);
        s.appendText(where, args, "biz_no", str(b, "bizNo"), true);
        return s.queryAppendPage("wms_scale_reading_log", where.toString(), args, "id DESC", b);
    }

    // ==================== M4-17 分拣播种（依赖 PTL） ====================

    public Map<String, Object> sortWallCreate(Map<String, Object> b) {
        String code = str(b, "wallCode");
        String name = str(b, "wallName");
        Long warehouseId = lng(b, "warehouseId");
        int slotCount = intOf(b, "slotCount", 8);
        if (!StringUtils.hasText(code) || !StringUtils.hasText(name) || warehouseId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "wallCode/wallName/warehouseId 必填");
        }
        if (slotCount <= 0 || slotCount > 100) throw new BusinessException(BizCode.BIZ_FAIL, "slotCount 需在 1~100");
        s.requireWarehouseScope(warehouseId);
        if (s.count("SELECT COUNT(*) FROM wms_sort_wall WHERE wall_code = ? AND deleted = 0", code) > 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "播种墙编码已存在：" + code);
        }
        final int fSlots = slotCount;
        return s.idempotent(str(b, "requestId"), "V56_SORT_WALL", () -> {
            long id = IdWorker.getId();
            s.jdbcTemplate.update("""
                    INSERT INTO wms_sort_wall
                      (id, wall_code, wall_name, warehouse_id, slot_count, status, remark,
                       request_id, create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, 'ACTIVE', ?, ?, ?, NOW(), ?, NOW(), 0)
                    """, id, code, name, warehouseId, fSlots, str(b, "remark"),
                    str(b, "requestId"), operator(), operator());
            return Map.of("id", String.valueOf(id), "wallCode", code, "slotCount", fSlots, "status", "ACTIVE");
        });
    }

    public Map<String, Object> sortTaskCreate(Map<String, Object> b) {
        Long wallId = lng(b, "wallId");
        Long skuId = lng(b, "skuId");
        BigDecimal planQty = dec(b, "planQty");
        requirePositive(planQty, "planQty");
        s.requireSku(skuId);
        Map<String, Object> wall = s.one("SELECT * FROM wms_sort_wall WHERE id = ? AND deleted = 0", wallId);
        if (wall == null) throw new BusinessException(BizCode.NOT_FOUND, "播种墙不存在：" + wallId);
        s.requireWarehouseScope(toLong(wall.get("warehouseId")));
        if (!"ACTIVE".equals(str(wall, "status"))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "播种墙已停用");
        }
        List<?> rawSlots = b.get("slots") instanceof List<?> l ? l : List.of();
        List<Map<String, Object>> slots = new ArrayList<>();
        BigDecimal sum = BigDecimal.ZERO;
        for (Object o : rawSlots) {
            if (!(o instanceof Map<?, ?> mm)) throw new BusinessException(BizCode.BIZ_FAIL, "slots 明细格式错误");
            Map<String, Object> m = new LinkedHashMap<>();
            mm.forEach((k, v) -> m.put(String.valueOf(k), v));
            String tagCode = str(m, "tagCode");
            String orderNo = str(m, "orderNo");
            BigDecimal qty = dec(m, "planQty");
            requirePositive(qty, "slots.planQty");
            Map<String, Object> tag = requireTag(tagCode);
            if (!toLong(wall.get("warehouseId")).equals(toLong(tag.get("warehouseId")))) {
                throw new BusinessException(BizCode.BIZ_FAIL, "标签不属于播种墙所在仓库：" + tagCode);
            }
            if (!StringUtils.hasText(orderNo)) throw new BusinessException(BizCode.BIZ_FAIL, "slots.orderNo 必填");
            int slotNo = intOf(m, "slotNo", slots.size() + 1);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("slotNo", slotNo);
            row.put("tagCode", tagCode);
            row.put("orderNo", orderNo);
            row.put("planQty", qty);
            slots.add(row);
            sum = sum.add(qty);
        }
        if (sum.compareTo(planQty) != 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "格口数量合计必须等于 planQty：" + plain(planQty));
        }
        return s.idempotent(str(b, "requestId"), "V56_SORT_TASK_CREATE", () -> {
            long id = IdWorker.getId();
            String taskNo = nextNo("SORT");
            s.jdbcTemplate.update("""
                    INSERT INTO wms_sort_task
                      (id, task_no, wall_id, wave_no, sku_id, plan_qty, sorted_qty, status,
                       remark, request_id, create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, 0, 'CREATED', ?, ?, ?, NOW(), ?, NOW(), 0)
                    """, id, taskNo, wallId, str(b, "waveNo"), skuId, planQty,
                    str(b, "remark"), str(b, "requestId"), operator(), operator());
            for (Map<String, Object> slot : slots) {
                s.jdbcTemplate.update("""
                        INSERT INTO wms_sort_task_slot
                          (id, task_no, slot_no, tag_code, order_no, sku_id, plan_qty, confirmed_qty,
                           status, create_by, create_time, update_by, update_time, deleted)
                        VALUES (?, ?, ?, ?, ?, ?, ?, 0, 'PENDING', ?, NOW(), ?, NOW(), 0)
                        """, IdWorker.getId(), taskNo, slot.get("slotNo"), slot.get("tagCode"),
                        slot.get("orderNo"), skuId, slot.get("planQty"), operator(), operator());
            }
            return Map.of("id", String.valueOf(id), "taskNo", taskNo, "status", "CREATED",
                    "slotCount", slots.size(), "planQty", planQty);
        });
    }

    public Map<String, Object> sortSlotConfirm(Map<String, Object> b) {
        String taskNo = str(b, "taskNo");
        Integer slotNo = intOf(b, "slotNo", 0);
        if (!StringUtils.hasText(taskNo) || slotNo <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "taskNo/slotNo 必填");
        }
        Map<String, Object> task = requireSortTask(taskNo);
        if (!"CREATED".equals(str(task, "status")) && !"SORTING".equals(str(task, "status"))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "播种任务状态不允许确认：" + str(task, "status"));
        }
        Map<String, Object> slot = s.one("""
                SELECT * FROM wms_sort_task_slot
                WHERE task_no = ? AND slot_no = ? AND status = 'PENDING' AND deleted = 0
                """, taskNo, slotNo);
        if (slot == null) throw new BusinessException(BizCode.FIELD_READONLY, "播种格口不存在或已确认");
        String tagCode = str(slot, "tagCode");
        Map<String, Object> tag = requireTag(tagCode);
        if (!"LIT".equals(str(tag, "status"))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "依赖 PTL：标签 " + tagCode + " 未点亮");
        }
        BigDecimal planQty = new BigDecimal(String.valueOf(slot.get("planQty")));
        BigDecimal qty = dec(b, "confirmedQty");
        if (qty == null) qty = planQty;
        if (qty.signum() <= 0 || qty.compareTo(planQty) > 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "confirmedQty 必须大于 0 且不超过格口计划量");
        }
        final BigDecimal fQty = qty;
        return s.idempotent(str(b, "requestId"), "V56_SORT_CONFIRM", () -> {
            int n = s.jdbcTemplate.update("""
                    UPDATE wms_sort_task_slot SET confirmed_qty = ?, status = 'CONFIRMED',
                       confirmed_at = NOW(), update_by = ?, update_time = NOW()
                    WHERE id = ? AND status = 'PENDING' AND deleted = 0
                    """, fQty, operator(), slot.get("id"));
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "格口状态已被其他操作处理");
            s.jdbcTemplate.update("""
                    UPDATE wms_ptl_tag SET status = 'CONFIRMED', confirmed_qty = ?, confirmed_at = NOW(),
                       update_by = ?, update_time = NOW()
                    WHERE id = ? AND status = 'LIT' AND deleted = 0
                    """, fQty, operator(), tag.get("id"));
            appendSignal(tagCode, "CONFIRM", "{\"qty\":" + plain(fQty) + ",\"orderNo\":\""
                    + str(slot, "orderNo") + "\"}", taskNo, str(b, "requestId"));
            int pending = s.count("""
                    SELECT COUNT(*) FROM wms_sort_task_slot
                    WHERE task_no = ? AND status = 'PENDING' AND deleted = 0
                    """, taskNo);
            String next = pending == 0 ? "DONE" : "SORTING";
            s.jdbcTemplate.update("""
                    UPDATE wms_sort_task SET status = ?, sorted_qty = sorted_qty + ?,
                       update_by = ?, update_time = NOW()
                    WHERE id = ? AND status IN ('CREATED','SORTING') AND deleted = 0
                    """, next, fQty, operator(), task.get("id"));
            Map<String, Object> dev = s.requireDevice(toLong(tag.get("deviceId")), "PTL_CONTROLLER", false);
            s.recordUsage(toLong(tag.get("deviceId")), str(dev, "deviceCode"), "SORT", taskNo, tagCode, 15);
            return Map.of("taskNo", taskNo, "slotNo", slotNo, "tagCode", tagCode,
                    "status", next, "confirmedQty", fQty);
        });
    }

    public Map<String, Object> sortComplete(Map<String, Object> b) {
        String taskNo = str(b, "taskNo");
        Map<String, Object> task = requireSortTask(taskNo);
        if (s.count("SELECT COUNT(*) FROM wms_sort_task_slot WHERE task_no = ? AND status = 'PENDING' AND deleted = 0",
                taskNo) > 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "仍有未播种格口，不可完工");
        }
        return s.idempotent(str(b, "requestId"), "V56_SORT_COMPLETE", () -> {
            s.transition("wms_sort_task", toLong(task.get("id")), str(task, "status"), "DONE", null);
            return Map.of("taskNo", taskNo, "status", "DONE");
        });
    }

    public Map<String, Object> sortCancel(Map<String, Object> b) {
        String taskNo = str(b, "taskNo");
        Map<String, Object> task = requireSortTask(taskNo);
        return s.idempotent(str(b, "requestId"), "V56_SORT_CANCEL", () -> {
            s.transition("wms_sort_task", toLong(task.get("id")), str(task, "status"), "CANCELLED",
                    "remark = ?", str(b, "reason"));
            return Map.of("taskNo", taskNo, "status", "CANCELLED");
        });
    }

    public Map<String, Object> sortPage(Map<String, Object> b) {
        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        s.appendText(where, args, "task_no", str(b, "taskNo"), true);
        s.appendText(where, args, "status", str(b, "status"), false);
        return s.queryPage("wms_sort_task", where.toString(), args, "id DESC", b);
    }

    public Map<String, Object> sortDetail(String taskNo) {
        Map<String, Object> task = requireSortTask(taskNo);
        return Map.of("task", s.rows("SELECT * FROM wms_sort_task WHERE id = ?", task.get("id")).get(0),
                "slots", s.rows("SELECT * FROM wms_sort_task_slot WHERE task_no = ? AND deleted = 0 ORDER BY slot_no",
                        taskNo));
    }

    private Map<String, Object> requireSortTask(String taskNo) {
        if (!StringUtils.hasText(taskNo)) throw new BusinessException(BizCode.BIZ_FAIL, "taskNo 必填");
        Map<String, Object> task = s.one("SELECT * FROM wms_sort_task WHERE task_no = ? AND deleted = 0", taskNo);
        if (task == null) throw new BusinessException(BizCode.NOT_FOUND, "播种任务不存在：" + taskNo);
        return task;
    }
}
