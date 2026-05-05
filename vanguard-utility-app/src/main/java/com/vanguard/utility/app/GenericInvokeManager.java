package com.vanguard.utility.app;

import com.vanguard.utility.app.model.GenericInvokeParam;
import org.apache.dubbo.config.ReferenceConfig;
import org.apache.dubbo.config.utils.SimpleReferenceCache;
import org.apache.dubbo.rpc.service.GenericService;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

/**
 * @deprecated Use {@link com.vanguard.utility.app.infra.rpc.DubboGenericInvokeFactory} instead.
 */
@Deprecated
@Service
public class GenericInvokeManager {

    private final SimpleReferenceCache cache = SimpleReferenceCache.getCache();

    public Object invoke(GenericInvokeParam param) {
        ReferenceConfig<GenericService> reference = new ReferenceConfig<>();
        reference.setInterface(param.getService());
        reference.setGeneric("true");
        reference.setCheck(false);

        if (StringUtils.hasText(param.getGroup())) {
            reference.setGroup(param.getGroup());
        }
        if (StringUtils.hasText(param.getVersion())) {
            reference.setVersion(param.getVersion());
        }
        if (StringUtils.hasText(param.getUrl())) {
            reference.setUrl(param.getUrl());
        }
        if (param.getTimeoutMs() != null && param.getTimeoutMs() > 0) {
            reference.setTimeout(param.getTimeoutMs());
        }

        GenericService genericService = cache.get(reference);
        String[] parameterTypes = param.getParameterTypes().toArray(new String[0]);
        Object[] arguments = param.getArguments().toArray(new Object[0]);
        return genericService.$invoke(param.getMethod(), parameterTypes, arguments);
    }
}
