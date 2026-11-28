package lab.algorithms;

import lab.DisseminationAlgorithm;

import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;

@Configuration(proxyBeanMethods = false)
@ComponentScan(
        basePackageClasses = AlgorithmConfiguration.class,
        useDefaultFilters = false,
        includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = DisseminationAlgorithm.class))
class AlgorithmConfiguration {}
