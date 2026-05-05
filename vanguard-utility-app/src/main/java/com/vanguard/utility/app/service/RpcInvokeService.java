package com.vanguard.utility.app.service;

import com.vanguard.utility.app.infra.rpc.DubboGenericInvokeFactory;
import com.vanguard.utility.app.model.RpcDubboRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.concurrent.CompletableFuture;

@Service
public class RpcInvokeService {

    private static final Logger logger = LoggerFactory.getLogger(RpcInvokeService.class);

    @Autowired
    private DubboGenericInvokeFactory dubboGenericInvokeFactory;

    public Object invokeRpc(RpcDubboRequest request) {
        logger.debug("RPC invoke - interface: {}, method: {}, paramTypes: {}, params: {}",
                request.getInterfaceName(), request.getMethodName(),
                Arrays.toString(request.getParamTypes()), Arrays.toString(request.getParams()));

        Object result = dubboGenericInvokeFactory.invoke(
                request.getInterfaceName(),
                request.getMethodName(),
                request.getParamTypes(),
                request.getParams(),
                request.getGroup(),
                request.getVersion(),
                request.getUrl(),
                request.getTimeoutMs()
        );

        logger.info("RPC invoke result type: {}", result != null ? result.getClass() : "null");
        return result;
    }

    public CompletableFuture<Object> invokeRpcAsync(RpcDubboRequest request) {
        logger.debug("Async RPC invoke - interface: {}, method: {}",
                request.getInterfaceName(), request.getMethodName());

        return dubboGenericInvokeFactory.invokeAsync(
                request.getInterfaceName(),
                request.getMethodName(),
                request.getParamTypes(),
                request.getParams()
        );
    }
}
