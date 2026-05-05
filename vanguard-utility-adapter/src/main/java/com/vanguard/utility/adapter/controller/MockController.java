package com.vanguard.utility.adapter.controller;

import com.vanguard.utility.adapter.common.ApiResponse;
import com.vanguard.utility.app.MockServiceManager;
import com.vanguard.utility.client.mock.MockContext;
import com.vanguard.utility.client.mock.MockResult;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequestMapping("/mock")
public class MockController {

    private final MockServiceManager mockServiceManager;

    public MockController(MockServiceManager mockServiceManager) {
        this.mockServiceManager = mockServiceManager;
    }

    @PostMapping("/dubbo")
    public ApiResponse<MockResult> dubboMock(@RequestBody MockContext request) {
        return ApiResponse.success(mockServiceManager.forwardContext(request));
    }
}
