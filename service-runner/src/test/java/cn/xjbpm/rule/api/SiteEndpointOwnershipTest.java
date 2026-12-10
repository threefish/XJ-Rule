/**
 * Copyright 2025 threefish.
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package cn.xjbpm.rule.api;

import cn.xjbpm.rule.error.NotFoundException;
import cn.xjbpm.rule.service.SiteDataService;
import cn.xjbpm.rule.service.SiteFileService;
import cn.xjbpm.rule.service.SiteService;
import cn.xjbpm.rule.vo.SiteDataVO;
import cn.xjbpm.rule.vo.SiteVO;
import cn.xjbpm.rule.vo.common.IDRequestVO;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 站点管理端每个按 id 操作的端点都必须经过 findAccessible，
 * 新增端点若漏掉归属校验，本测试会因未调用而失败。
 */
class SiteEndpointOwnershipTest {

    private static final Long SITE_ID = 1L;

    private final SiteService siteService = mock(SiteService.class);
    private final SiteFileService siteFileService = mock(SiteFileService.class);
    private final SiteManageApi siteApi = new SiteManageApi(siteService, siteFileService);

    @Test
    void everySiteFileEndpointChecksOwnership() throws Exception {
        when(siteService.findAccessible(SITE_ID)).thenThrow(NotFoundException.of("站点"));

        assertThatThrownBy(() -> siteApi.detail(idRequest()))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> siteApi.files(fileQuery()))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> siteApi.fileContent(fileRequest()))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> siteApi.saveFile(saveFileRequest()))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> siteApi.moveNode(moveRequest()))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> siteApi.createDir(fileRequest()))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> siteApi.deleteDir(fileRequest()))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> siteApi.deleteFile(fileRequest()))
                .isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> siteApi.uploadAsset(SITE_ID, null, null))
                .isInstanceOf(NotFoundException.class);

        verify(siteService, times(9)).findAccessible(SITE_ID);
    }

    @Test
    void everySiteDataEndpointChecksOwnership() {
        SiteDataService siteDataService = mock(SiteDataService.class);
        SiteDataManageApi dataApi = new SiteDataManageApi(siteService, siteDataService);
        when(siteService.findAccessible(SITE_ID)).thenThrow(NotFoundException.of("站点"));

        assertThatThrownBy(() -> dataApi.overview(idRequest()))
                .isInstanceOf(NotFoundException.class);
        SiteDataVO.RecordQuery recordQuery = new SiteDataVO.RecordQuery();
        recordQuery.setId(SITE_ID);
        assertThatThrownBy(() -> dataApi.records(null, recordQuery))
                .isInstanceOf(NotFoundException.class);
        SiteDataVO.AggregateRequest aggregateRequest = new SiteDataVO.AggregateRequest();
        aggregateRequest.setId(SITE_ID);
        assertThatThrownBy(() -> dataApi.aggregate(aggregateRequest))
                .isInstanceOf(NotFoundException.class);
        SiteDataVO.DeleteRequest deleteRequest = new SiteDataVO.DeleteRequest();
        deleteRequest.setId(SITE_ID);
        assertThatThrownBy(() -> dataApi.deleteRecord(deleteRequest))
                .isInstanceOf(NotFoundException.class);

        verify(siteService, times(4)).findAccessible(SITE_ID);
    }

    private IDRequestVO idRequest() {
        IDRequestVO request = new IDRequestVO();
        request.setId(SITE_ID);
        return request;
    }

    private SiteVO.FileQuery fileQuery() {
        SiteVO.FileQuery query = new SiteVO.FileQuery();
        query.setId(SITE_ID);
        return query;
    }

    private SiteManageApi.FileRequest fileRequest() {
        SiteManageApi.FileRequest request = new SiteManageApi.FileRequest();
        request.setId(SITE_ID);
        return request;
    }

    private SiteVO.SaveFileRequest saveFileRequest() {
        SiteVO.SaveFileRequest request = new SiteVO.SaveFileRequest();
        request.setId(SITE_ID);
        return request;
    }

    private SiteVO.MoveRequest moveRequest() {
        SiteVO.MoveRequest request = new SiteVO.MoveRequest();
        request.setId(SITE_ID);
        return request;
    }
}
