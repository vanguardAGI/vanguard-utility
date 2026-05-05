package com.vanguard.utility.app.executor;

import com.vanguard.utility.app.MockServiceManager;
import com.vanguard.utility.client.mock.MockContext;
import com.vanguard.utility.client.mock.MockResult;
import com.vanguard.utility.client.mock.MockService;
import org.apache.dubbo.config.annotation.DubboService;

@DubboService(protocol = "dubbo")
public class MockServiceProvider implements MockService {

    private final MockServiceManager mockServiceManager;

    public MockServiceProvider(MockServiceManager mockServiceManager) {
        this.mockServiceManager = mockServiceManager;
    }

    @Override
    public MockResult mock(MockContext mockContext) {
        return mockServiceManager.forwardContext(mockContext);
    }
}
