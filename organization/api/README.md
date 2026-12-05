# organization/api

What Porelo asks of its organization, in plain data: no path and no commit, so that nothing here says how it is kept. The
one thing a store asks back is `IdentitySource`, who says whose keys are whose. It needs `wire` alone.
`ForgeAddress` reads the three forms a forge hands out for a repository and leaves user information out of any text;
`OrganizationUnreachable` says why the organization could not be reached, for any adapter.
