package dev.labs.commerce.common.web.contract;

import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * shared/common 단독으로 {@code @WebMvcTest} 슬라이스를 띄우기 위한 테스트 전용 부트 설정.
 * <p>
 * advice 패키지를 컴포넌트 스캔하지 않도록 별도 패키지에 둔다.
 * 공통 에러 핸들러는 {@code AutoConfigureWebMvc.imports}에 등록된 자동 구성으로만 로드된다.
 */
@SpringBootApplication
public class ErrorContractTestApplication {
}
