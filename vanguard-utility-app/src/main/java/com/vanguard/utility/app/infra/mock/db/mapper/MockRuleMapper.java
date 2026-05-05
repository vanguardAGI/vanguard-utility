package com.vanguard.utility.app.infra.mock.db.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.vanguard.utility.app.infra.mock.db.po.MockRule;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface MockRuleMapper extends BaseMapper<MockRule> {
}
