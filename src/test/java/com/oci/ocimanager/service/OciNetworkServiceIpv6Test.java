package com.oci.ocimanager.service;

import com.oci.ocimanager.config.OciProperties;
import com.oracle.bmc.core.ComputeClient;
import com.oracle.bmc.core.VirtualNetworkClient;
import com.oracle.bmc.core.model.Ipv6;
import com.oracle.bmc.core.model.Subnet;
import com.oracle.bmc.core.model.Vcn;
import com.oracle.bmc.core.model.Vnic;
import com.oracle.bmc.core.model.VnicAttachment;
import com.oracle.bmc.core.responses.CreateIpv6Response;
import com.oracle.bmc.core.responses.GetSubnetResponse;
import com.oracle.bmc.core.responses.GetVcnResponse;
import com.oracle.bmc.core.responses.GetVnicResponse;
import com.oracle.bmc.core.responses.ListIpv6sResponse;
import com.oracle.bmc.core.responses.ListVnicAttachmentsResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

class OciNetworkServiceIpv6Test {
    private static final String ACCOUNT = "ipv6-test";
    private static final String INSTANCE = "ocid1.instance.oc1.ap-tokyo-1.ipv6test";
    private static final String VNIC = "target-vnic";
    private static final String IP = "2001:db8::10";

    private final OciNetworkService service = new OciNetworkService();
    private final VirtualNetworkClient network = mock(VirtualNetworkClient.class);
    private final LocalCacheService.ValueOperations cacheValues = mock(LocalCacheService.ValueOperations.class);

    @BeforeEach
    void setUp() throws Exception {
        OciProperties properties = new OciProperties();
        OciProperties.Account account = new OciProperties.Account();
        account.setTenancy("test-tenancy");
        properties.setAccounts(Map.of(ACCOUNT, account));
        OciClientManagerService manager = mock(OciClientManagerService.class);
        OciClientWrapper wrapper = mock(OciClientWrapper.class);
        ComputeClient compute = mock(ComputeClient.class);
        LocalCacheService cache = mock(LocalCacheService.class);
        when(cache.opsForValue()).thenReturn(cacheValues);
        when(manager.getOciClients(ACCOUNT)).thenReturn(wrapper);
        when(wrapper.getComputeClientForRegion("ap-tokyo-1")).thenReturn(compute);
        when(wrapper.getVncClientForRegion("ap-tokyo-1")).thenReturn(network);
        when(compute.listVnicAttachments(argThat(r -> INSTANCE.equals(r.getInstanceId()))))
                .thenReturn(ListVnicAttachmentsResponse.builder()
                        .items(List.of(VnicAttachment.builder().vnicId(VNIC).build())).build());
        when(network.getVnic(any())).thenReturn(GetVnicResponse.builder()
                .vnic(Vnic.builder().id(VNIC).subnetId("shared-subnet").build()).build());
        ReflectionTestUtils.setField(service, "ociProperties", properties);
        ReflectionTestUtils.setField(service, "clientManager", manager);
        ReflectionTestUtils.setField(service, "redisTemplate", cache);
    }

    @Test
    void assignsAddressWithoutTouchingSharedPolicy() throws Exception {
        when(network.listIpv6s(any())).thenReturn(ListIpv6sResponse.builder().items(List.of()).build());
        when(network.getSubnet(any())).thenReturn(GetSubnetResponse.builder().subnet(Subnet.builder()
                .vcnId("vcn").ipv6CidrBlocks(List.of("2001:db8::/64"))
                .securityListIds(List.of("shared-list")).routeTableId("custom-route-table").build()).build());
        when(network.getVcn(any())).thenReturn(GetVcnResponse.builder()
                .vcn(Vcn.builder().ipv6CidrBlocks(List.of("2001:db8::/56")).build()).build());
        when(network.createIpv6(any())).thenReturn(CreateIpv6Response.builder()
                .ipv6(Ipv6.builder().ipAddress(IP).build()).build());

        assertEquals(IP, service.enableIpv6(INSTANCE, ACCOUNT));
        verify(network).createIpv6(argThat(r -> VNIC.equals(r.getCreateIpv6Details().getVnicId())));
        verify(cacheValues).set("oci:ipv6:" + INSTANCE, IP, 30, TimeUnit.DAYS);
        verify(network, never()).addIpv6VcnCidr(any());
        verify(network, never()).addIpv6SubnetCidr(any());
        verifyNoSharedPolicyAccess();
    }

    @Test
    void reusesAvailableAddressWithoutProvisioning() throws Exception {
        when(network.listIpv6s(argThat(r -> VNIC.equals(r.getVnicId())))).thenReturn(ListIpv6sResponse.builder()
                .items(List.of(Ipv6.builder().ipAddress(IP).lifecycleState(Ipv6.LifecycleState.Available).build())).build());

        assertEquals(IP, service.enableIpv6(INSTANCE, ACCOUNT));
        verify(cacheValues).set("oci:ipv6:" + INSTANCE, IP, 30, TimeUnit.DAYS);
        verify(network, never()).createIpv6(any());
        verify(network, never()).getSubnet(any());
        verify(network, never()).getVcn(any());
        verifyNoSharedPolicyAccess();
    }

    private void verifyNoSharedPolicyAccess() {
        verify(network, never()).listInternetGateways(any());
        verify(network, never()).getRouteTable(any());
        verify(network, never()).updateRouteTable(any());
        verify(network, never()).getSecurityList(any());
        verify(network, never()).updateSecurityList(any());
    }
}
