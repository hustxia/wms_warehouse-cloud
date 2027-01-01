package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V56DeviceService;
import com.wms_warehouse.service.V56HardwareService;
import com.wms_warehouse.service.V56IndustryService;
import com.wms_warehouse.service.V56Support;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * V5.6 行业扩展与硬件统一入口（网关 /wms_inventory/** → wms-inventory）。
 * 权限点见 {@code V56ApiPerms}（fail-closed）：device / hardware / industry。
 * 本版全部为设备档案 + 模拟采集，零库存写、不进主线断言。
 */
@RestController
public class V56Controller {

    @Autowired
    private V56Support support;
    @Autowired
    private V56DeviceService device;
    @Autowired
    private V56HardwareService hardware;
    @Autowired
    private V56IndustryService industry;

    private static Map<String, Object> body(Map<String, Object> b) {
        return V56Support.body(b);
    }

    @GetMapping("/wms_inventory/v56/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(support.meta());
    }

    // ---------------- M1-16 设备档案 / M13-9 利用率 ----------------

    @PostMapping("/wms_inventory/v56/device/create")
    public Result<Map<String, Object>> deviceCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(device.deviceCreate(body(b)));
    }

    @PostMapping("/wms_inventory/v56/device/status")
    public Result<Map<String, Object>> deviceStatus(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(device.deviceStatus(body(b)));
    }

    @PostMapping("/wms_inventory/v56/device/page")
    public Result<Map<String, Object>> devicePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(device.devicePage(body(b)));
    }

    @GetMapping("/wms_inventory/v56/device/detail")
    public Result<Map<String, Object>> deviceDetail(@RequestParam("deviceId") String deviceId) {
        return Result.ok(device.deviceDetail(deviceId));
    }

    @PostMapping("/wms_inventory/v56/device/printers")
    public Result<Map<String, Object>> printers(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(device.printers(body(b)));
    }

    @PostMapping("/wms_inventory/v56/usage/log")
    public Result<Map<String, Object>> usageLog(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(device.usageLog(body(b)));
    }

    @PostMapping("/wms_inventory/v56/usage/utilization")
    public Result<Map<String, Object>> utilization(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(device.utilization(body(b)));
    }

    // ---------------- M12-12 语音拣货 ----------------

    @PostMapping("/wms_inventory/v56/voice/create")
    public Result<Map<String, Object>> voiceCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.voiceCreate(body(b)));
    }

    @PostMapping("/wms_inventory/v56/voice/confirm")
    public Result<Map<String, Object>> voiceConfirm(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.voiceConfirm(body(b)));
    }

    @PostMapping("/wms_inventory/v56/voice/complete")
    public Result<Map<String, Object>> voiceComplete(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.voiceComplete(body(b)));
    }

    @PostMapping("/wms_inventory/v56/voice/cancel")
    public Result<Map<String, Object>> voiceCancel(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.voiceCancel(body(b)));
    }

    @PostMapping("/wms_inventory/v56/voice/page")
    public Result<Map<String, Object>> voicePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.voicePage(body(b)));
    }

    @GetMapping("/wms_inventory/v56/voice/detail")
    public Result<Map<String, Object>> voiceDetail(@RequestParam("sessionNo") String sessionNo) {
        return Result.ok(hardware.voiceDetail(sessionNo));
    }

    // ---------------- M12-13 电子标签 PTL ----------------

    @PostMapping("/wms_inventory/v56/ptl/tag/create")
    public Result<Map<String, Object>> ptlTagCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.ptlTagCreate(body(b)));
    }

    @PostMapping("/wms_inventory/v56/ptl/tag/page")
    public Result<Map<String, Object>> ptlTagPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.ptlTagPage(body(b)));
    }

    @PostMapping("/wms_inventory/v56/ptl/light")
    public Result<Map<String, Object>> ptlLight(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.ptlLight(body(b)));
    }

    @PostMapping("/wms_inventory/v56/ptl/confirm")
    public Result<Map<String, Object>> ptlConfirm(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.ptlConfirm(body(b)));
    }

    @PostMapping("/wms_inventory/v56/ptl/off")
    public Result<Map<String, Object>> ptlOff(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.ptlOff(body(b)));
    }

    @PostMapping("/wms_inventory/v56/ptl/signal/page")
    public Result<Map<String, Object>> ptlSignalPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.ptlSignalPage(body(b)));
    }

    // ---------------- M15-8 RFID / M15-10 称重 ----------------

    @PostMapping("/wms_inventory/v56/rfid/read")
    public Result<Map<String, Object>> rfidRead(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.rfid(b, "READ"));
    }

    @PostMapping("/wms_inventory/v56/rfid/write")
    public Result<Map<String, Object>> rfidWrite(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.rfid(b, "WRITE"));
    }

    @PostMapping("/wms_inventory/v56/rfid/page")
    public Result<Map<String, Object>> rfidPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.rfidPage(body(b)));
    }

    @PostMapping("/wms_inventory/v56/scale/read")
    public Result<Map<String, Object>> scaleRead(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.scaleRead(body(b)));
    }

    @PostMapping("/wms_inventory/v56/scale/page")
    public Result<Map<String, Object>> scalePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.scalePage(body(b)));
    }

    // ---------------- M4-17 分拣播种 ----------------

    @PostMapping("/wms_inventory/v56/sort/wall/create")
    public Result<Map<String, Object>> sortWallCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.sortWallCreate(body(b)));
    }

    @PostMapping("/wms_inventory/v56/sort/task/create")
    public Result<Map<String, Object>> sortTaskCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.sortTaskCreate(body(b)));
    }

    @PostMapping("/wms_inventory/v56/sort/slot/confirm")
    public Result<Map<String, Object>> sortSlotConfirm(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.sortSlotConfirm(body(b)));
    }

    @PostMapping("/wms_inventory/v56/sort/complete")
    public Result<Map<String, Object>> sortComplete(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.sortComplete(body(b)));
    }

    @PostMapping("/wms_inventory/v56/sort/cancel")
    public Result<Map<String, Object>> sortCancel(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.sortCancel(body(b)));
    }

    @PostMapping("/wms_inventory/v56/sort/page")
    public Result<Map<String, Object>> sortPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(hardware.sortPage(body(b)));
    }

    @GetMapping("/wms_inventory/v56/sort/detail")
    public Result<Map<String, Object>> sortDetail(@RequestParam("taskNo") String taskNo) {
        return Result.ok(hardware.sortDetail(taskNo));
    }

    // ---------------- M14-5 2D 库位 / M14-6 大屏 ----------------

    @PostMapping("/wms_inventory/v56/location/map")
    public Result<Map<String, Object>> locationMap(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.locationMap(body(b)));
    }

    @GetMapping("/wms_inventory/v56/screen/status")
    public Result<Map<String, Object>> screenStatus() {
        return Result.ok(industry.screenStatus(Map.of()));
    }

    // ---------------- M19-5 冷链温控 ----------------

    @PostMapping("/wms_inventory/v56/temp/threshold/upsert")
    public Result<Map<String, Object>> tempThresholdUpsert(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.tempThresholdUpsert(body(b)));
    }

    @PostMapping("/wms_inventory/v56/temp/sample")
    public Result<Map<String, Object>> tempSample(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.tempSample(body(b)));
    }

    @PostMapping("/wms_inventory/v56/temp/sample/page")
    public Result<Map<String, Object>> tempSamplePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.tempSamplePage(body(b)));
    }

    // ---------------- M19-6 危险品 / 特殊物料 ----------------

    @PostMapping("/wms_inventory/v56/hazmat/material/upsert")
    public Result<Map<String, Object>> hazmatMaterialUpsert(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.hazmatMaterialUpsert(body(b)));
    }

    @PostMapping("/wms_inventory/v56/hazmat/rule/upsert")
    public Result<Map<String, Object>> hazmatRuleUpsert(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.hazmatRuleUpsert(body(b)));
    }

    @PostMapping("/wms_inventory/v56/hazmat/check")
    public Result<Map<String, Object>> hazmatCheck(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.hazmatCheck(body(b)));
    }

    @PostMapping("/wms_inventory/v56/hazmat/page")
    public Result<Map<String, Object>> hazmatPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.hazmatPage(body(b)));
    }

    @PostMapping("/wms_inventory/v56/hazmat/rule/page")
    public Result<Map<String, Object>> hazmatRulePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.hazmatRulePage(body(b)));
    }

    // ---------------- M20-7 数据归档 ----------------

    @PostMapping("/wms_inventory/v56/archive/create")
    public Result<Map<String, Object>> archiveCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.archiveCreate(body(b)));
    }

    @PostMapping("/wms_inventory/v56/archive/sample/add")
    public Result<Map<String, Object>> archiveSampleAdd(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.archiveSampleAdd(body(b)));
    }

    @PostMapping("/wms_inventory/v56/archive/page")
    public Result<Map<String, Object>> archivePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.archivePage(body(b)));
    }

    @PostMapping("/wms_inventory/v56/archive/sample/page")
    public Result<Map<String, Object>> archiveSamplePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.archiveSamplePage(body(b)));
    }

    // ---------------- M13-14 自定义报表目录 ----------------

    @PostMapping("/wms_inventory/v56/report/upsert")
    public Result<Map<String, Object>> reportUpsert(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.reportUpsert(body(b)));
    }

    @PostMapping("/wms_inventory/v56/report/export")
    public Result<Map<String, Object>> reportExport(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.reportExport(body(b)));
    }

    @PostMapping("/wms_inventory/v56/report/page")
    public Result<Map<String, Object>> reportPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.reportPage(body(b)));
    }

    @PostMapping("/wms_inventory/v56/report/export/page")
    public Result<Map<String, Object>> reportExportPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(industry.reportExportPage(body(b)));
    }
}
