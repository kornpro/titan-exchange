package com.titanexchange.alert;

import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface OperationalAlertMapper {
  int enqueueJwksFailure(String sourceId);

  int detect(int staleSeconds);

  OperationalAlert claim();

  int finish(OperationalAlert alert);
}
